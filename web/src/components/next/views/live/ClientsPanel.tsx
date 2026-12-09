import { createSignal, For, onCleanup, onMount, Show } from 'solid-js'
import { kickStreamClient, listStreamClients } from '../../../../api/client'
import { t, tCount } from '../../../../lib/i18n'
import { observeChildTransitions } from '../../lib/animateList'
import { Panel, Badge, Empty, Button } from '../../ui'
import { SettingItem, useInspectorSection } from '../../ui/SettingItem'

interface ClientSummary {
  httpClients: string[]
  httpCount: number
  rtspCount: number
  maxHttp: number
  // Remaining lane counts (issue #38); absent on older firmware — those
  // badges withhold themselves rather than printing undefined.
  whepCount?: number
  h264Count?: number
  hlsCount?: number
  rtmpCount?: number
  whipCount?: number
  srtCount?: number
}

/**
 * Connected viewers with kick, ported from the classic ClientsCard.
 * Self-polls on a visibility-gated 3s cadence so the list stays honest
 * without touching the main status ladder. A viewer-role session sees
 * the list but the kick buttons are disabled — the list itself is a read.
 */
export default function ClientsPanel(props: { readOnly?: () => boolean } = {}) {
  const inspector = useInspectorSection()
  const readOnly = () => props.readOnly?.() === true || inspector?.readOnly() === true
  const [clients, setClients] = createSignal<ClientSummary | null>(null)
  const [error, setError] = createSignal('')
  const [kicking, setKicking] = createSignal('')
  const [kicked, setKicked] = createSignal('')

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
    if (readOnly() || kicking()) return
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

  // The header badge: total preview viewers across the preview lanes
  // (issue #38) — absent lanes on older firmware count as 0 here.
  const previewTotal = () => {
    const c = clients()
    if (!c) return 0
    return c.httpCount + (c.h264Count ?? 0) + (c.hlsCount ?? 0) + (c.whepCount ?? 0)
  }

  onMount(() => {
    void refresh()
    const timer = setInterval(refresh, 3000)
    onCleanup(() => clearInterval(timer))
  })

  return (
    <Panel
      title={t('clients.title')}
      badge={
        <Show when={clients()}>
          <Badge tone={previewTotal() > 0 ? 'accent' : 'neutral'} mono>
            {previewTotal()}
          </Badge>
        </Show>
      }
    >
      <SettingItem id="clients.list">
        <Show when={error()}>
          <div class="nx-banner nx-banner-danger" role="alert">{error()}</div>
        </Show>

        <Show when={clients()} fallback={<Empty title={t('clients.waiting')} />}>
          <div class="nx-clients-lanes">
            <span class="nx-clients-lanes-label">{t('clients.previewStreams')}</span>
            <Badge tone={clients()!.httpCount > 0 ? 'accent' : 'neutral'} mono>MJPEG {clients()!.httpCount}</Badge>
            <Show when={clients()!.h264Count !== undefined}>
              <Badge tone={(clients()!.h264Count ?? 0) > 0 ? 'accent' : 'neutral'} mono>H264 {clients()!.h264Count}</Badge>
            </Show>
            <Show when={clients()!.hlsCount !== undefined}>
              <Badge tone={(clients()!.hlsCount ?? 0) > 0 ? 'accent' : 'neutral'} mono>HLS {clients()!.hlsCount}</Badge>
            </Show>
            <Show when={clients()!.whepCount !== undefined}>
              <Badge tone={(clients()!.whepCount ?? 0) > 0 ? 'accent' : 'neutral'} mono>WHEP {clients()!.whepCount}</Badge>
            </Show>
          </div>
          <div class="nx-clients-lanes">
            <span class="nx-clients-lanes-label">{t('clients.streamProtocols')}</span>
            <Badge tone={clients()!.rtspCount > 0 ? 'accent' : 'neutral'} mono>RTSP {clients()!.rtspCount}</Badge>
            <Show when={clients()!.whipCount !== undefined}>
              <Badge tone={(clients()!.whipCount ?? 0) > 0 ? 'accent' : 'neutral'} mono>WHIP {clients()!.whipCount}</Badge>
            </Show>
            <Show when={clients()!.rtmpCount !== undefined}>
              <Badge tone={(clients()!.rtmpCount ?? 0) > 0 ? 'accent' : 'neutral'} mono>RTMP {clients()!.rtmpCount}</Badge>
            </Show>
            <Show when={clients()!.srtCount !== undefined}>
              <Badge tone={(clients()!.srtCount ?? 0) > 0 ? 'accent' : 'neutral'} mono>SRT {clients()!.srtCount}</Badge>
            </Show>
          </div>
          <ul
            class="nx-clients"
            ref={(el: HTMLUListElement) => {
              const stop = observeChildTransitions(el, { animateHeight: true })
              onCleanup(stop)
            }}
          >
            <For each={clients()!.httpClients} fallback={
              <li class="nx-clients-empty">
                {t('clients.noHttp')}.
                <Show when={clients()!.rtspCount > 0}>
                  {' '}{tCount('clients.rtspCount', clients()!.rtspCount)}.
                </Show>
              </li>
            }>
              {(id) => (
                <li class="nx-clients-row">
                  <span class="nx-clients-id nx-mono" title={id}>{id}</span>
                  <Show when={kicked() === id} fallback={
                    <Button
                      size="sm"
                      variant="danger-soft"
                      disabled={kicking() !== '' || readOnly()}
                      tooltip={readOnly() ? t('clients.readOnlyTitle') : undefined}
                      onClick={() => void handleKick(id)}
                      ariaLabel={t('clients.kick')}
                    >
                      {kicking() === id ? t('clients.kicking') : t('clients.kick')}
                    </Button>
                  }>
                    <span class="nx-clients-kicked">{t('clients.kicked')}</span>
                  </Show>
                </li>
              )}
            </For>
          </ul>
          {/* The slot line is a fact, not chrome: with no answer from the
              rig (fields missing on the wire) the line withholds itself
              rather than printing undefined for a measurement. */}
          <Show when={Number.isFinite(clients()!.httpCount) && Number.isFinite(clients()!.maxHttp)}>
            <div class="nx-field-hint">
              {t('clients.slotsInUse', { used: clients()!.httpCount, max: clients()!.maxHttp })}
            </div>
          </Show>
        </Show>
      </SettingItem>
    </Panel>
  )
}
