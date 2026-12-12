import { For, Show } from 'solid-js'
import SettingsCard from './SettingsCard'
import { t, tCount } from '../lib/i18n'
import { createClientsList } from '../hooks/useClientsList'
import { clientLabel } from '../lib/clientAddress'

/**
 * Live viewer list with kick. The backend already exposed
 * GET/DELETE /api/stream/clients; this is its missing surface.
 * Self-polls on a visibility-gated 3s cadence so the list stays
 * honest without touching the main status ladder. A viewer-role
 * session sees the list but the kick buttons are disabled — the list
 * itself is a read.
 */
export default function ClientsCard(props: { readOnly?: () => boolean } = {}) {
  // Thin skin over hooks/useClientsList (the useGalleryPager precedent):
  // the 3s self-poll (now on the shared createVisiblePoll seam — hidden-tab
  // ticks skip, mount/post-kick reads run) and the kick live in the
  // factory; this file keeps the classic markup. The kick is readOnly-
  // gated in the factory now (the next panel's shape), not only here.
  const { clients, error, kicking, kicked, lanes, handleKick } = createClientsList({
    readOnly: props.readOnly,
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
                  {/* The host each viewer connected from, beside its id (issue #41). */}
                  <span class="client-id" title={id}>{clientLabel(id, clients()!.httpClientAddresses?.[id])}</span>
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
          {/* The slot line withholds itself when the rig sent no finite
              counts (the next panel's guard — printing undefined was wrong). */}
          <Show when={Number.isFinite(clients()!.httpCount) && Number.isFinite(clients()!.maxHttp)}>
            <div class="clients-cap-row">
              <span>{t('clients.slotsInUse', { used: clients()!.httpCount, max: clients()!.maxHttp })}</span>
            </div>
          </Show>
        </Show>
      </div>
    </SettingsCard>
  )
}
