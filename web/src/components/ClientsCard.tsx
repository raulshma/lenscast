import { createSignal, For, onCleanup, onMount, Show } from 'solid-js'
import { kickStreamClient, listStreamClients } from '../api/client'
import SettingsCard from './SettingsCard'
import { t, tCount } from '../lib/i18n'
import { clientLanes } from '../lib/streamClientLanes'
import type { StreamClients } from '../types'

/**
 * Live viewer list with kick. The backend already exposed
 * GET/DELETE /api/stream/clients; this is its missing surface.
 * Self-polls on a visibility-gated 3s cadence so the list stays
 * honest without touching the main status ladder. A viewer-role
 * session sees the list but the kick buttons are disabled — the list
 * itself is a read.
 */
export default function ClientsCard(props: { readOnly?: () => boolean } = {}) {
  const [clients, setClients] = createSignal<StreamClients | null>(null)
  const [error, setError] = createSignal('')
  const [kicking, setKicking] = createSignal('')
  const [kicked, setKicked] = createSignal('')
  const lanes = () => clientLanes(clients()!)

  async function refresh() {
    if (typeof document !== 'undefined' && document.hidden) return
    try {
      setClients(await listStreamClients())
      setError('')
    } catch (e: any) {
      setError(e?.message || t('clients.listFailed'))
    }
  }

  async function handleKick(id: string) {
    if (kicking()) return
    setKicking(id)
    try {
      await kickStreamClient(id)
      setKicked(id)
      setTimeout(() => setKicked(''), 2500)
      await refresh()
    } catch (e: any) {
      setError(e?.message || t('clients.kickFailed'))
    } finally {
      setKicking('')
    }
  }

  onMount(() => {
    void refresh()
    const timer = setInterval(refresh, 3000)
    onCleanup(() => clearInterval(timer))
  })

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <rect x="2" y="3" width="20" height="14" rx="2" />
          <line x1="8" y1="21" x2="16" y2="21" />
          <line x1="12" y1="17" x2="12" y2="21" />
        </svg>
      }
      title={t('clients.title')}
    >
      <div class="clients-card-body">
        <Show when={error()}>
          <div class="status-banner status-banner-error" role="alert">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{error()}</span>
          </div>
        </Show>

        <Show when={clients()} fallback={
          <div class="clients-empty">{t('clients.waiting')}</div>
        }>
          <div class="clients-count-row">
            <span class="clients-count-badge" title={t('clients.slotsTitle')}>
              <For each={lanes().preview}>
                {(entry) => (
                  <Show when={entry.present}>
                    {entry.count}<span class="clients-count-sep">{entry.label}</span>
                  </Show>
                )}
              </For>
            </span>
            <span class="clients-count-badge" title={t('clients.slotsTitle')}>
              <For each={lanes().protocol}>
                {(entry) => (
                  <Show when={entry.present}>
                    {entry.count}<span class="clients-count-sep">{entry.label}</span>
                  </Show>
                )}
              </For>
            </span>
          </div>
          <ul class="clients-list">
            <For each={clients()!.httpClients} fallback={
              <li class="clients-empty">
                {t('clients.noHttp')}
                <Show when={clients()!.rtspCount > 0}>
                  {' '}· {tCount('clients.rtspCount', clients()!.rtspCount)}
                </Show>
              </li>
            }>
              {(id) => (
                <li class="client-row">
                  <span class="client-id" title={id}>{id}</span>
                  <Show when={kicked() === id} fallback={
                    <button
                      type="button"
                      class="client-kick-btn"
                      disabled={kicking() !== '' || props.readOnly?.() === true}
                      title={props.readOnly?.() === true ? t('clients.readOnlyTitle') : undefined}
                      onClick={() => void handleKick(id)}
                    >
                      {kicking() === id ? t('clients.kicking') : t('clients.kick')}
                    </button>
                  }>
                    <span class="client-kicked">{t('clients.kicked')}</span>
                  </Show>
                </li>
              )}
            </For>
          </ul>
          <div class="clients-cap-row">
            <span>{t('clients.slotsInUse', { used: clients()!.httpCount, max: clients()!.maxHttp })}</span>
          </div>
        </Show>
      </div>
    </SettingsCard>
  )
}
