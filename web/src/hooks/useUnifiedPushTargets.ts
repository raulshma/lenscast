import { createSignal, onMount, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import type { UnifiedPushTargetInfo } from '../api/client'
import { t } from '../lib/i18n'
import { copyText } from '../lib/share'

/**
 * The UnifiedPush targets behavior, one factory consumed by two thin
 * skins: the classic `components/UnifiedPushCard.tsx` and the next kit
 * panel `components/next/views/system/cards/UnifiedPushPanel.tsx` (the
 * useClientsList precedent: the factory owns the target list read, the
 * remove→refresh→message choreography and the VAPID copy; the skins keep
 * only markup).
 *
 * The twins were verbatim-identical except the next panel's additive
 * readOnly gate at the top of `remove` (now a factory option classic
 * simply doesn't pass). `refresh` and `copyVapid` were ungated in both
 * twins and stay ungated.
 */

export interface UnifiedPushTargetsDeps {
  /** True for a viewer-role session: removing a target is gated off in the handler itself. */
  readOnly?: Accessor<boolean>
  /** API seams — production defaults are the api client; tests inject fakes. */
  listUnifiedPushTargets?: typeof api.listUnifiedPushTargets
  removeUnifiedPushTarget?: typeof api.removeUnifiedPushTarget
}

export interface UnifiedPushTargets {
  targets: Accessor<UnifiedPushTargetInfo[]>
  setTargets: Setter<UnifiedPushTargetInfo[]>
  /** The server-owned cap; null until the first successful read. */
  maxTargets: Accessor<number | null>
  setMaxTargets: Setter<number | null>
  vapid: Accessor<string>
  setVapid: Setter<string>
  loading: Accessor<boolean>
  setLoading: Setter<boolean>
  message: Accessor<string>
  setMessage: Setter<string>
  readOnly: Accessor<boolean>
  refresh: () => Promise<void>
  remove: (endpoint: string) => Promise<void>
  copyVapid: () => Promise<void>
}

export function createUnifiedPushTargets(deps: UnifiedPushTargetsDeps = {}): UnifiedPushTargets {
  const listUnifiedPushTargetsApi = deps.listUnifiedPushTargets ?? api.listUnifiedPushTargets
  const removeUnifiedPushTargetApi = deps.removeUnifiedPushTarget ?? api.removeUnifiedPushTarget

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [targets, setTargets] = createSignal<UnifiedPushTargetInfo[]>([])
  // The server owns the cap (PushSubscriptionPolicy.MAX_UNIFIEDPUSH_TARGETS);
  // null until the first successful read, so the skins never duplicate it.
  const [maxTargets, setMaxTargets] = createSignal<number | null>(null)
  const [vapid, setVapid] = createSignal('')
  const [loading, setLoading] = createSignal(false)
  const [message, setMessage] = createSignal('')

  async function refresh() {
    setLoading(true)
    try {
      const response = await listUnifiedPushTargetsApi()
      setTargets(response.targets ?? [])
      setMaxTargets(response.maxTargets)
      setVapid(response.vapidPublicKey ?? '')
    } catch (e) {
      setMessage(e instanceof Error ? e.message : t('unifiedPush.loadFailed'))
    } finally {
      setLoading(false)
    }
  }

  async function remove(endpoint: string) {
    if (readOnly()) return
    try {
      await removeUnifiedPushTargetApi(endpoint)
      await refresh()
      setMessage(t('unifiedPush.removed'))
    } catch (e) {
      setMessage(e instanceof Error ? e.message : t('unifiedPush.removeFailed'))
    }
  }

  // The shared copyText ladder (Clipboard API → execCommand): on a
  // plain-HTTP origin navigator.clipboard is undefined and this used to
  // always report copyFailed; now it gains the exec fallback.
  async function copyVapid() {
    setMessage((await copyText(vapid())) ? t('unifiedPush.copied') : t('unifiedPush.copyFailed'))
  }

  onMount(() => {
    void refresh()
  })

  return {
    targets, setTargets,
    maxTargets, setMaxTargets,
    vapid, setVapid,
    loading, setLoading,
    message, setMessage,
    readOnly,
    refresh,
    remove,
    copyVapid,
  }
}
