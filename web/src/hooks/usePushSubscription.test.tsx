// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import {
  createPushSubscription,
  localizedPermissionLabel,
  SUPPORT_HINTS,
  type PushNotificationLike,
  type PushServiceWorkerLike,
  type PushSubscription,
  type PushSubscriptionDeps,
} from './usePushSubscription'
import { urlBase64ToUint8Array, type PushSupportInput } from '../lib/push'
import { t } from '../lib/i18n'

/**
 * The shared web-push subscription behavior (the useClientsList factory
 * pattern) against injected browser/API seams: the mount refresh reads the
 * tri-state + permission, enable runs permission → SW register → subscribe
 * under the server's VAPID key (`getVapidPublicKey`, unchanged sourcing) →
 * POST behind the busy guard, disable unsubscribes locally then best-effort
 * deletes server-side, and readOnly refuses both verbs in `runGuarded`.
 */

const SUPPORTED_INPUT: PushSupportInput = {
  isSecureContext: true,
  navigator: { serviceWorker: {} },
  PushManager: {},
  Notification: { permission: 'default' },
}

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function makeBrowser(opts: { existing?: boolean } = {}) {
  const subscription = {
    endpoint: 'https://push.example/sub',
    unsubscribe: vi.fn(async () => true),
    toJSON: () => ({ keys: { p256dh: 'p256dh-key', auth: 'auth-key' } }),
  }
  const existing = opts.existing ? subscription : null
  const registration = {
    pushManager: {
      getSubscription: vi.fn(async () => existing),
      subscribe: vi.fn(
        async (_options: { userVisibleOnly: boolean; applicationServerKey: Uint8Array<ArrayBuffer> }) =>
          subscription,
      ),
    },
  }
  const serviceWorker: PushServiceWorkerLike = {
    getRegistration: vi.fn(async () => registration),
    register: vi.fn(async () => registration),
    ready: Promise.resolve(registration),
  }
  const notification: PushNotificationLike = {
    permission: 'default',
    requestPermission: vi.fn(async () => 'granted'),
  }
  return { subscription, registration, serviceWorker, notification }
}

function makeApi() {
  const getVapidPublicKey = vi.fn(async () => ({ publicKey: 'test-vapid-key' }))
  const subscribePush = vi.fn(
    async (_body: { endpoint: string; p256dh: string; auth: string }) => ({ success: true }),
  )
  const deletePushSubscription = vi.fn(async (_endpoint: string) => ({ success: true }))
  return { getVapidPublicKey, subscribePush, deletePushSubscription }
}

function mountPush(deps: PushSubscriptionDeps) {
  let push!: PushSubscription
  const view = render(() => {
    push = createPushSubscription(deps)
    return <div data-testid="push" />
  })
  return { push: () => push, view }
}

function mountDeps(browser = makeBrowser(), api = makeApi(), extra: Partial<PushSubscriptionDeps> = {}) {
  return {
    browser,
    api,
    deps: {
      serviceWorker: browser.serviceWorker,
      notification: browser.notification,
      pushSupportInput: SUPPORTED_INPUT,
      getVapidPublicKey: api.getVapidPublicKey,
      subscribePush: api.subscribePush,
      deletePushSubscription: api.deletePushSubscription,
      ...extra,
    } satisfies PushSubscriptionDeps,
  }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('createPushSubscription refresh + support', () => {
  it('reads the support verdict and the mount subscription tri-state', async () => {
    const { deps, browser } = mountDeps(makeBrowser({ existing: true }))
    browser.notification.permission = 'granted'
    const { push } = mountPush(deps)

    await vi.waitFor(() => expect(push().subscribed()).toBe(true))
    expect(push().support).toBe('supported')
    expect(push().supported).toBe(true)
    expect(push().permission()).toBe('granted')
    expect(browser.registration.pushManager.getSubscription).toHaveBeenCalledWith()
  })

  it('reports not-subscribed when the browser holds no subscription', async () => {
    const { deps } = mountDeps(makeBrowser({ existing: false }))
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(false))
  })

  it('refreshSubscription re-reads the live notification permission', async () => {
    const { deps, browser } = mountDeps()
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(false))

    browser.notification.permission = 'denied'
    await push().refreshSubscription()
    expect(push().permission()).toBe('denied')
  })

  it('an insecure context verdict carries its hint and localized permission labels', () => {
    const { deps } = mountDeps(makeBrowser(), makeApi(), {
      pushSupportInput: { ...SUPPORTED_INPUT, isSecureContext: false },
    })
    const { push } = mountPush(deps)
    expect(push().support).toBe('insecure-context')
    expect(push().supported).toBe(false)
    expect(SUPPORT_HINTS[push().support]()).toBe(t('push.insecure'))
    expect(localizedPermissionLabel('granted')).toBe(t('push.allowed'))
    expect(localizedPermissionLabel('denied')).toBe(t('push.blocked'))
    expect(localizedPermissionLabel(undefined)).toBe(t('push.unknown'))
  })
})

describe('createPushSubscription enable', () => {
  it('subscribes under the server VAPID key, posts the keys, and reports enabled', async () => {
    const { deps, browser, api } = mountDeps(makeBrowser({ existing: false }))
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(false))

    push().enable()
    await vi.waitFor(() => expect(push().subscribed()).toBe(true))

    expect(browser.notification.requestPermission).toHaveBeenCalledTimes(1)
    expect(browser.serviceWorker.register).toHaveBeenCalledWith('/push-sw.js')
    expect(api.getVapidPublicKey).toHaveBeenCalledTimes(1)
    const subscribeOpts = browser.registration.pushManager.subscribe.mock.calls[0][0]
    expect(subscribeOpts.userVisibleOnly).toBe(true)
    expect(subscribeOpts.applicationServerKey).toEqual(urlBase64ToUint8Array('test-vapid-key'))
    expect(api.subscribePush).toHaveBeenCalledWith({
      endpoint: 'https://push.example/sub',
      p256dh: 'p256dh-key',
      auth: 'auth-key',
    })
    expect(push().message()).toBe(t('push.enabledMsg'))
    expect(push().busy()).toBe(false)
  })

  it('a denied permission stops before registering and says so', async () => {
    const { deps, browser, api } = mountDeps(makeBrowser({ existing: false }))
    vi.mocked(browser.notification.requestPermission).mockResolvedValue('denied')
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(false))

    push().enable()
    await vi.waitFor(() => expect(push().busy()).toBe(false))
    expect(push().message()).toBe(t('push.permissionDeniedMsg'))
    expect(push().subscribed()).toBe(false)
    expect(browser.serviceWorker.register).not.toHaveBeenCalled()
    expect(api.getVapidPublicKey).not.toHaveBeenCalled()
  })

  it('the busy guard swallows a second enable while one is in flight', async () => {
    const gate = deferred<string>()
    const { deps, browser } = mountDeps(makeBrowser({ existing: false }))
    vi.mocked(browser.notification.requestPermission).mockReturnValue(gate.promise)
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(false))

    push().enable()
    expect(push().busy()).toBe(true)
    push().enable()
    expect(browser.notification.requestPermission).toHaveBeenCalledTimes(1)

    gate.resolve('granted')
    await vi.waitFor(() => expect(push().busy()).toBe(false))
    expect(push().subscribed()).toBe(true)
    expect(browser.notification.requestPermission).toHaveBeenCalledTimes(1)
  })

  it('a device rejection surfaces as the message and stays unsubscribed', async () => {
    const { deps, api } = mountDeps(makeBrowser({ existing: false }))
    api.subscribePush.mockResolvedValue({ success: false })
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(false))

    push().enable()
    await vi.waitFor(() => expect(push().busy()).toBe(false))
    expect(push().message()).toBe(t('push.rejected'))
    expect(push().subscribed()).toBe(false)
  })
})

describe('createPushSubscription disable + readOnly', () => {
  it('unsubscribes locally, then deletes the endpoint on the device', async () => {
    const { deps, browser, api } = mountDeps(makeBrowser({ existing: true }))
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(true))

    push().disable()
    await vi.waitFor(() => expect(push().busy()).toBe(false))
    expect(browser.subscription.unsubscribe).toHaveBeenCalledTimes(1)
    expect(api.deletePushSubscription).toHaveBeenCalledWith('https://push.example/sub')
    expect(push().subscribed()).toBe(false)
    expect(push().message()).toBe(t('push.disabledMsg'))
  })

  it('an unreachable device does not strand the local unsubscribe', async () => {
    const { deps, browser, api } = mountDeps(makeBrowser({ existing: true }))
    api.deletePushSubscription.mockRejectedValue(new Error('device gone'))
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(true))

    push().disable()
    await vi.waitFor(() => expect(push().busy()).toBe(false))
    expect(browser.subscription.unsubscribe).toHaveBeenCalledTimes(1)
    expect(push().subscribed()).toBe(false)
    expect(push().message()).toBe(t('push.disabledMsg'))
  })

  it('readOnly gates enable and disable in runGuarded, while refresh still reads', async () => {
    const { deps, browser } = mountDeps(makeBrowser({ existing: true }), makeApi(), {
      readOnly: () => true,
    })
    const { push } = mountPush(deps)
    await vi.waitFor(() => expect(push().subscribed()).toBe(true))

    push().enable()
    push().disable()
    expect(browser.notification.requestPermission).not.toHaveBeenCalled()
    expect(browser.subscription.unsubscribe).not.toHaveBeenCalled()
    expect(push().busy()).toBe(false)
    expect(push().message()).toBe('')
  })
})
