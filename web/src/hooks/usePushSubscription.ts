import { createSignal, onMount, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import {
  permissionLabel,
  pushSupport,
  urlBase64ToUint8Array,
  type PushSupportInput,
  type PushSupportReason,
} from '../lib/push'
import { runGuarded } from '../lib/runGuarded'
import { t } from '../lib/i18n'

/**
 * The Web Push subscription behavior, one factory consumed by two thin
 * skins: the classic `components/PushCard.tsx` and the next kit panel
 * `components/next/views/system/cards/PushPanel.tsx` (the useClientsList
 * precedent: the factory owns the service-worker/VAPID lifecycle and the
 * guarded enable/disable; the skins keep only markup).
 *
 * The twins were verbatim-identical except the next panel's additive
 * readOnly gate in `runGuarded` (now a factory option classic simply
 * doesn't pass). Key sourcing is unchanged: enable subscribes under the
 * server's VAPID public key from `getVapidPublicKey()` (/api/push/vapid-public),
 * exactly as both skins did — never a status/settings-derived key.
 */

/**
 * The reason each unsupported verdict shows, so a hidden or disabled feature
 * explains itself instead of silently vanishing — plain http:// LAN IPs are
 * the common case (Web Push needs the HTTPS dashboard mode's secure context).
 * The hints are functions so the strings track the current locale.
 */
export const SUPPORT_HINTS: Record<PushSupportReason, () => string> = {
  supported: () => '',
  'insecure-context': () => t('push.insecure'),
  'no-service-worker': () => t('push.noSW'),
  'no-push-manager': () => t('push.noPushManager'),
  'permission-denied': () => t('push.permissionDeniedHint'),
}

/** Localizes lib/push's stable English permission labels at the UI layer. */
export function localizedPermissionLabel(permission: string | undefined): string {
  switch (permissionLabel(permission)) {
    case 'Allowed': return t('push.allowed')
    case 'Blocked': return t('push.blocked')
    case 'Not requested': return t('push.notRequested')
    default: return t('push.unknown')
  }
}

/** Structural subset of PushSubscription the lifecycle touches (the real one satisfies it). */
export interface PushSubscriptionLike {
  endpoint: string
  unsubscribe: () => Promise<boolean>
  toJSON: () => { keys?: { p256dh?: string; auth?: string } | null }
}

/** Structural subset of PushManager the lifecycle touches. */
export interface PushManagerLike {
  getSubscription: () => Promise<PushSubscriptionLike | null>
  subscribe: (options: {
    userVisibleOnly: boolean
    applicationServerKey: Uint8Array<ArrayBuffer>
  }) => Promise<PushSubscriptionLike>
}

/** Structural subset of ServiceWorkerRegistration the lifecycle touches. */
export interface PushRegistrationLike {
  pushManager: PushManagerLike
}

/** Structural subset of ServiceWorkerContainer the lifecycle touches. */
export interface PushServiceWorkerLike {
  getRegistration: (scope?: string) => Promise<PushRegistrationLike | undefined>
  register: (url: string) => Promise<PushRegistrationLike>
  ready: Promise<PushRegistrationLike>
}

/** Structural subset of the Notification global the lifecycle touches. */
export interface PushNotificationLike {
  permission: string
  requestPermission: () => Promise<string>
}

export interface PushSubscriptionDeps {
  /** True for a viewer-role session: enable/disable refuse in `runGuarded` itself. */
  readOnly?: Accessor<boolean>
  /** Browser seams — production defaults are the window globals; tests inject fakes. */
  serviceWorker?: PushServiceWorkerLike
  notification?: PushNotificationLike
  /** Overrides the window-derived support verdict input (tests). */
  pushSupportInput?: PushSupportInput
  /** API seams — production defaults are the api client; tests inject fakes. */
  getVapidPublicKey?: typeof api.getVapidPublicKey
  subscribePush?: typeof api.subscribePush
  deletePushSubscription?: typeof api.deletePushSubscription
}

export interface PushSubscription {
  /** Why the feature is (or is not) available in this browser, read once at setup. */
  support: PushSupportReason
  supported: boolean
  permission: Accessor<string | undefined>
  setPermission: Setter<string | undefined>
  /** Tri-state: undefined = checking, false = not subscribed, true = subscribed. */
  subscribed: Accessor<boolean | undefined>
  setSubscribed: Setter<boolean | undefined>
  busy: Accessor<boolean>
  setBusy: Setter<boolean>
  message: Accessor<string>
  setMessage: Setter<string>
  readOnly: Accessor<boolean>
  refreshSubscription: () => Promise<void>
  enable: () => void
  disable: () => void
}

export function createPushSubscription(deps: PushSubscriptionDeps = {}): PushSubscription {
  const getVapidPublicKeyApi = deps.getVapidPublicKey ?? api.getVapidPublicKey
  const subscribePushApi = deps.subscribePush ?? api.subscribePush
  const deletePushSubscriptionApi = deps.deletePushSubscription ?? api.deletePushSubscription

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const serviceWorker: PushServiceWorkerLike | undefined =
    deps.serviceWorker ?? (navigator.serviceWorker as unknown as PushServiceWorkerLike | undefined)
  const notification: PushNotificationLike | undefined =
    deps.notification ?? (typeof Notification !== 'undefined' ? Notification : undefined)

  // The support verdict is a property of the browser, not of time — read once
  // at setup (the skins only mount in the browser, never on a server).
  const support: PushSupportReason = pushSupport(
    deps.pushSupportInput ?? {
      isSecureContext: window.isSecureContext,
      navigator: window.navigator,
      PushManager: window.PushManager,
      Notification: notification,
    },
  )
  const supported = support === 'supported'

  const [permission, setPermission] = createSignal<string | undefined>(notification?.permission)
  // tri-state: undefined = checking, false = not subscribed, true = subscribed.
  const [subscribed, setSubscribed] = createSignal<boolean | undefined>(undefined)
  const [busy, setBusy] = createSignal(false)
  const [message, setMessage] = createSignal('')

  onMount(() => {
    void refreshSubscription()
  })

  async function refreshSubscription() {
    try {
      const registration = await serviceWorker!.getRegistration('/push-sw.js')
      const existing = await registration?.pushManager.getSubscription()
      setSubscribed(existing != null)
      if (notification) setPermission(notification.permission)
    } catch {
      setSubscribed(false)
    }
  }

  // Push surfaces failures on its message slot instead of swallowing them:
  // onStart pre-clears the slot, onError maps the failure onto it.
  const guardOptions = {
    busy,
    setBusy,
    readOnly,
    onStart: () => setMessage(''),
    onError: (err: unknown) => setMessage(err instanceof Error ? err.message : t('push.actionFailed')),
  }

  /** Enable: permission → SW register → subscribe under the phone's VAPID key → POST. */
  function enable() {
    runGuarded(guardOptions, async () => {
      const permissionResult = await notification!.requestPermission()
      setPermission(permissionResult)
      if (permissionResult !== 'granted') {
        setMessage(t('push.permissionDeniedMsg'))
        return
      }
      const registration = await serviceWorker!.register('/push-sw.js')
      await serviceWorker!.ready
      const { publicKey } = await getVapidPublicKeyApi()
      const subscription = await registration.pushManager.subscribe({
        userVisibleOnly: true,
        applicationServerKey: urlBase64ToUint8Array(publicKey),
      })
      const keys = subscription.toJSON().keys
      const p256dh = keys?.p256dh
      const auth = keys?.auth
      if (!p256dh || !auth) throw new Error(t('push.incomplete'))
      const result = await subscribePushApi({ endpoint: subscription.endpoint, p256dh, auth })
      if (!result.success) throw new Error(t('push.rejected'))
      setSubscribed(true)
      setMessage(t('push.enabledMsg'))
    })
  }

  /** Disable: unsubscribe the browser, then drop the endpoint on the device. */
  function disable() {
    runGuarded(guardOptions, async () => {
      const registration = await serviceWorker!.getRegistration('/push-sw.js')
      const existing = await registration?.pushManager.getSubscription()
      if (existing) {
        await existing.unsubscribe()
        // Best-effort: an unreachable device must not strand the browser
        // subscription, so the local unsubscribe has already happened.
        await deletePushSubscriptionApi(existing.endpoint).catch(() => undefined)
      }
      setSubscribed(false)
      setMessage(t('push.disabledMsg'))
    })
  }

  return {
    support,
    supported,
    permission, setPermission,
    subscribed, setSubscribed,
    busy, setBusy,
    message, setMessage,
    readOnly,
    refreshSubscription,
    enable,
    disable,
  }
}
