import { createSignal, onCleanup, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import type { StreamClients } from '../types'
import { t } from '../lib/i18n'
import { runGuarded } from '../lib/runGuarded'
import { clientLanes, previewViewerTotal, type ClientLane } from '../lib/streamClientLanes'
import { createVisiblePoll } from './visiblePoll'

/**
 * The connected-viewers list's behavior, one factory consumed by two thin
 * skins: the classic `components/ClientsCard.tsx` and the next kit panel
 * `components/next/views/live/ClientsPanel.tsx` (the useGalleryPager
 * precedent: the factory owns the self-poll and the kick; the skins keep
 * only markup).
 *
 * Both skins hand-rolled the same poll — an immediate refresh plus a 3s
 * interval, with the hidden-tab check inside `refresh` itself. The factory
 * rides the shared `createVisiblePoll` instead: interval ticks are gated
 * while the tab is hidden (the same cadence, now through the one poll
 * seam every other panel uses), while the mount fetch and the post-kick
 * refresh run unconditionally — the latter is a user-initiated read and
 * was previously swallowed whole if the tab happened to be hidden.
 *
 * Where the twins had diverged, the correct/fixed behavior wins: the kick
 * is readOnly-gated in the handler itself (the next panel's shape; the
 * classic card relied on its button's `disabled` alone), and the kicked
 * flash timer is cancelled on unmount and superseded on a re-kick (both
 * skins leaked it and could clear a newer flash early).
 */

export const CLIENTS_POLL_MS = 3000
const KICKED_FLASH_MS = 2500

export interface ClientsListDeps {
  /** True for a viewer-role session: the list stays readable, the kick is gated off. */
  readOnly?: Accessor<boolean>
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  listStreamClients?: typeof api.listStreamClients
  kickStreamClient?: typeof api.kickStreamClient
  pollMs?: number
}

export interface ClientsList {
  clients: Accessor<StreamClients | null>
  setClients: Setter<StreamClients | null>
  error: Accessor<string>
  setError: Setter<string>
  kicking: Accessor<string>
  kicked: Accessor<string>
  readOnly: Accessor<boolean>
  /** The lane badges over the current roster (empty groups before the first answer). */
  lanes: Accessor<{ preview: ClientLane[]; protocol: ClientLane[] }>
  /** Total preview viewers across the preview lanes (issue #38); 0 before the first answer. */
  previewTotal: Accessor<number>
  refresh: () => Promise<void>
  handleKick: (id: string) => Promise<void>
  kick: (id: string) => Promise<void>
}

export function createClientsList(deps: ClientsListDeps = {}): ClientsList {
  const listStreamClientsApi = deps.listStreamClients ?? api.listStreamClients
  const kickStreamClientApi = deps.kickStreamClient ?? api.kickStreamClient
  const pollMs = deps.pollMs ?? CLIENTS_POLL_MS

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [clients, setClients] = createSignal<StreamClients | null>(null)
  const [error, setError] = createSignal('')
  const [kicking, setKicking] = createSignal('')
  const [kicked, setKicked] = createSignal('')

  let kickedTimer: ReturnType<typeof setTimeout> | null = null
  onCleanup(() => { if (kickedTimer) clearTimeout(kickedTimer) })

  async function refresh() {
    try {
      setClients(await listStreamClientsApi())
      setError('')
    } catch (e: any) {
      setError(e?.message || t('clients.listFailed'))
    }
  }

  // Self-poll on the shared visibility-gated seam (formerly hand-rolled
  // interval + hidden check in both skins): the mount read runs at once,
  // ticks skip while hidden.
  createVisiblePoll(() => void refresh(), pollMs)

  function handleKick(id: string) {
    // The latch adapter: `kicking` holds the in-flight row id ('' when idle),
    // so busy reads "some kick is running" and the setter maps true→id /
    // false→'', closing over this call's id exactly as the hand-rolled
    // setKicking(id) / setKicking('') pair did.
    return runGuarded(
      {
        busy: () => kicking() !== '',
        setBusy: (v: boolean) => setKicking(v ? id : ''),
        readOnly,
        onError: (e: any) => setError(e?.message || t('clients.kickFailed')),
      },
      async () => {
        await kickStreamClientApi(id)
        setKicked(id)
        if (kickedTimer) clearTimeout(kickedTimer)
        kickedTimer = setTimeout(() => setKicked(''), KICKED_FLASH_MS)
        await refresh()
      },
    )
  }

  const lanes = () => {
    const c = clients()
    return c ? clientLanes(c) : { preview: [] as ClientLane[], protocol: [] as ClientLane[] }
  }

  // The header badge total: absent lanes on older firmware count as 0.
  const previewTotal = () => {
    const c = clients()
    return c ? previewViewerTotal(c) : 0
  }

  return {
    clients, setClients,
    error, setError,
    kicking,
    kicked,
    readOnly,
    lanes,
    previewTotal,
    refresh,
    handleKick,
    kick: handleKick,
  }
}
