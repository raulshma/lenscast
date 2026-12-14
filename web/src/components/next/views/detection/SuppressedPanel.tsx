import { createEffect, createSignal, For, Show } from 'solid-js'
import type { SuppressedEpisode, SuppressedEpisodesResponse } from '../../../../types'
import { clearSuppressedEpisodes, getSuppressedEpisodes, getSuppressedSnapshot } from '../../../../api/client'
import { createVisiblePoll } from '../../../../hooks/visiblePoll'
import { t, tCount } from '../../../../lib/i18n'
import { timeLabel } from '../../../../lib/eventPresentation'
import { suppressedWhy, type MlGate } from '../../../../lib/motionSuggestion'
import { runGuarded } from '../../../../lib/runGuarded'
import { Badge, Button, ConfirmDialog, Drawer, Panel } from '../../ui'
import { useInspectorReadOnly } from '../../ui/SettingItem'

/** Rows the record shows before "Show All"; the record itself keeps up to its cap. */
const ROWS_SHOWN = 5

const POLL_MS = 60_000

/**
 * The record of episodes the gate suppressed (GET /api/detection/suppressed)
 * — the Logs view's third tab, moved out of the Security form's motion
 * diagnostics so the record has one home. Each entry is read against the
 * gate settings as they stand now, so a miss the settings have since fixed
 * says so. A row whose snapshot is on file opens it full-size (thumbnail
 * or its View key) in a drawer with the row's full reading — the episode
 * kept nothing in the gallery, so the snapshot itself is the asset to
 * see. A read that fails leaves the last good record standing under the
 * notice, and the next poll tries again; a clear runs behind its
 * confirmation and no poll in flight across it may refill the record.
 */
export default function SuppressedPanel(props: { gate: () => MlGate }) {
  const readOnly = useInspectorReadOnly()

  const [record, setRecord] = createSignal<SuppressedEpisodesResponse | null>(null)
  const [unavailable, setUnavailable] = createSignal(false)
  const [showAll, setShowAll] = createSignal(false)
  const [clearing, setClearing] = createSignal(false)
  const [confirming, setConfirming] = createSignal(false)
  const [clearFailed, setClearFailed] = createSignal(false)
  /** The entry whose snapshot the detail drawer has open, if any. */
  const [selectedId, setSelectedId] = createSignal<string | null>(null)
  /** Entry id → its snapshot as a data URL, or null once read and found gone. */
  const [thumbs, setThumbs] = createSignal<Readonly<Record<string, string | null>>>({})
  const reading = new Set<string>()
  /** Only the newest read may land: a poll in flight across a clear must not refill the record. */
  let newest = 0

  async function refresh() {
    const read = ++newest
    try {
      const listed = await getSuppressedEpisodes()
      if (read !== newest) return
      setRecord(listed)
      setUnavailable(false)
    } catch {
      if (read === newest) setUnavailable(true)
    }
  }
  createVisiblePoll(refresh, POLL_MS)

  const entries = () => record()?.entries ?? []
  const shown = () => (showAll() ? entries() : entries().slice(0, ROWS_SHOWN))

  const selectedEntry = () => entries().find((entry) => entry.id === selectedId())
  const openDetail = (id: string) => setSelectedId(id)
  const closeDetail = () => {
    const id = selectedId()
    setSelectedId(null)
    if (id) {
      // Focus returns to the row's View key (the drawer traps focus while open).
      setTimeout(() => {
        const escaped = typeof CSS !== 'undefined' && 'escape' in CSS ? CSS.escape(id) : id.replace(/["\\]/g, '\\$&')
        document.querySelector<HTMLElement>(`[data-suppressed-view="${escaped}"]`)?.focus()
      }, 0)
    }
  }
  // An entry that ages out of the record (or is cleared) closes its drawer
  // with it — an empty drawer would only say so confusingly.
  createEffect(() => {
    const id = selectedId()
    if (id && !entries().some((entry) => entry.id === id)) setSelectedId(null)
  })

  // Snapshots are read per entry and cached by id — a UUID, so an entry's
  // picture never changes under it — and only for the rows on screen: the
  // record keeps up to fifty, and "Show All" asks for the rest. Entries
  // aged out of the record (or cleared) drop out of the cache with it; a
  // read that fails is not cached, so the next poll's new record retries it.
  createEffect(() => {
    const listed = new Set(entries().map((entry) => entry.id))
    setThumbs((prev) => {
      const kept = Object.keys(prev).filter((id) => listed.has(id))
      return kept.length === Object.keys(prev).length ? prev : Object.fromEntries(kept.map((id) => [id, prev[id]]))
    })
  })

  createEffect(() => {
    for (const entry of shown()) {
      const id = entry.id
      if (id in thumbs() || reading.has(id)) continue
      reading.add(id)
      void getSuppressedSnapshot(id)
        .then((snapshot) => setThumbs((prev) => ({ ...prev, [id]: snapshot.snapshotJpegBase64 ?? null })))
        .catch(() => {})
        .finally(() => reading.delete(id))
    }
  })

  function openClear() {
    if (readOnly() || clearing()) return
    setConfirming(true)
  }

  function confirmClear() {
    return runGuarded(
      {
        busy: clearing,
        setBusy: setClearing,
        readOnly,
        // Post-latch, as before: bump the generation only once the clear is
        // actually latched, so a poll in flight across it cannot refill.
        onStart: () => {
          newest++
        },
        onError: () => {
          setClearFailed(true)
          setConfirming(false)
        },
      },
      async () => {
        await clearSuppressedEpisodes()
        // Inline fetch, not refresh(): the clear's busy flag is still up here.
        setRecord(await getSuppressedEpisodes())
        setClearFailed(false)
        setShowAll(false)
        setSelectedId(null)
        setConfirming(false)
      },
    )
  }

  function whyText(entry: SuppressedEpisode): string {
    const gate = props.gate()
    const why = suppressedWhy(entry.labels, gate)
    switch (why.kind) {
      case 'unknown': return t('security.diag.whyUnknown')
      case 'unclassed': return t('security.diag.whyUnclassed', { label: why.label, pct: why.percent })
      case 'classOff': return t('security.diag.whyClassOff', { label: why.label, pct: why.percent })
      case 'belowFloor': return t('security.diag.whyBelowFloor', { label: why.label, pct: why.percent, floor: gate.minScorePercent })
      case 'passesNow': return t('security.diag.whyPassesNow', { label: why.label, pct: why.percent, floor: gate.minScorePercent })
    }
  }

  return (
    <Panel
      title={t('security.diag.title')}
      badge={
        <Show when={record()}>
          {(value) => (
            <Badge tone="neutral" mono>
              {tCount('security.diag.entry', value().entries.length)}
            </Badge>
          )}
        </Show>
      }
    >
      <div class="nx-suppressed">
        <Show when={unavailable()}>
          <div class="nx-banner nx-banner-danger" role="alert">{t('security.diag.unavailable')}</div>
        </Show>

        <Show when={record()}>
          {(record) => (
            <div class="nx-diag-record">
              <div class="nx-diag-head">
                <span class="nx-field-hint">{t('security.diag.desc', { cap: record().cap })}</span>
                <Show when={!readOnly()}>
                  <Button size="sm" variant="ghost" disabled={clearing() || record().entries.length === 0} onClick={openClear}>
                    {t('security.diag.clear')}
                  </Button>
                </Show>
              </div>

              <Show when={clearFailed()}>
                <div class="nx-banner nx-banner-danger" role="alert">{t('security.diag.clearFailed')}</div>
              </Show>

              <Show
                when={record().entries.length > 0}
                fallback={<span class="nx-field-hint">{t('security.diag.empty')}</span>}
              >
                <div class="nx-log">
                  <For each={shown()}>
                    {(entry) => (
                      <div class="nx-log-row">
                        <Show
                          when={thumbs()[entry.id]}
                          fallback={
                            <Show
                              when={entry.id in thumbs()}
                              fallback={<div class="nx-log-thumb nx-log-thumb-empty" aria-hidden="true" />}
                            >
                              <div class="nx-log-thumb nx-log-thumb-empty nx-diag-thumb-empty">{t('security.diag.noSnapshot')}</div>
                            </Show>
                          }
                        >
                          {(jpeg) => (
                            <button
                              type="button"
                              class="nx-log-thumb-btn"
                              onClick={() => openDetail(entry.id)}
                              aria-label={t('security.diag.viewSnapshot')}
                              data-tooltip={t('security.diag.viewSnapshot')}
                            >
                              <img class="nx-log-thumb" alt={t('security.diag.snapshotAlt')} src={`data:image/jpeg;base64,${jpeg()}`} />
                            </button>
                          )}
                        </Show>
                        <div class="nx-log-body">
                          <div class="nx-log-line">
                            <span class="nx-log-time nx-mono">{timeLabel(entry.timestampMs)}</span>
                            <Show when={thumbs()[entry.id]}>
                              <button
                                type="button"
                                class="nx-log-clip"
                                data-suppressed-view={entry.id}
                                aria-label={t('security.diag.viewSnapshot')}
                                onClick={() => openDetail(entry.id)}
                              >
                                {t('security.diag.viewSnapshot')}
                              </button>
                            </Show>
                          </div>
                          <div class="nx-log-line nx-diag-why">{whyText(entry)}</div>
                          <Show when={entry.changedCells} fallback={null}>
                            {(cells) => (
                              <div class="nx-log-line nx-diag-meta">
                                {t('security.diag.changed', { cells: cells(), threshold: (entry.threshold ?? 0).toFixed(1) })}
                              </div>
                            )}
                          </Show>
                          <Show when={entry.zones.length > 0}>
                            <div class="nx-log-line nx-log-chips">
                              <For each={entry.zones}>
                                {(zone) => <span class="nx-chip">{zone}</span>}
                              </For>
                            </div>
                          </Show>
                        </div>
                      </div>
                    )}
                  </For>
                </div>
                <Show when={record().entries.length > ROWS_SHOWN}>
                  <div class="nx-log-foot">
                    <Button size="sm" variant="ghost" onClick={() => setShowAll(!showAll())}>
                      {showAll() ? t('security.diag.showFewer') : t('security.diag.showAll', { count: record().entries.length })}
                    </Button>
                  </div>
                </Show>
              </Show>
            </div>
          )}
        </Show>

        <ConfirmDialog
          open={confirming()}
          title={t('security.diag.clearTitle')}
          message={t('security.diag.clearMessage', { count: tCount('security.diag.entry', entries().length) })}
          confirmLabel={t('security.diag.clear')}
          danger
          busy={clearing()}
          onConfirm={confirmClear}
          onClose={() => setConfirming(false)}
        />

        <Drawer open={selectedId() != null} onClose={closeDetail} title={t('security.diag.title')}>
          <Show when={selectedEntry()}>
            {(entry) => (
              <div class="nx-event-detail-body">
                <Show when={thumbs()[entry().id]}>
                  {(jpeg) => (
                    <img
                      class="nx-event-detail-img"
                      alt={t('security.diag.snapshotAlt')}
                      src={`data:image/jpeg;base64,${jpeg()}`}
                      loading="lazy"
                    />
                  )}
                </Show>
                <div class="nx-log-line">
                  <span class="nx-log-time nx-mono">{timeLabel(entry().timestampMs)}</span>
                </div>
                <div class="nx-log-line nx-diag-why">{whyText(entry())}</div>
                <Show when={entry().changedCells} fallback={null}>
                  {(cells) => (
                    <div class="nx-log-line nx-diag-meta">
                      {t('security.diag.changed', { cells: cells(), threshold: (entry().threshold ?? 0).toFixed(1) })}
                    </div>
                  )}
                </Show>
                <Show when={entry().zones.length > 0}>
                  <div class="nx-log-line nx-log-chips">
                    <For each={entry().zones}>
                      {(zone) => <span class="nx-chip">{zone}</span>}
                    </For>
                  </div>
                </Show>
              </div>
            )}
          </Show>
        </Drawer>
      </div>
    </Panel>
  )
}
