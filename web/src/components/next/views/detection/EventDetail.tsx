import { createSignal, For, Show, type Accessor, type JSX } from 'solid-js'
import type { DetectionEvent } from '../../../../types'
import { eventClips } from '../../../../hooks/eventStreamCore'
import {
  actionLabel,
  eventLabels,
  eventTypeLabel,
  eventValueLabel,
  openClip,
  openPhoto,
  orderedActions,
} from '../../../../lib/eventPresentation'
import { formatDuration, formatMoment } from '../../../../lib/format'
import { t } from '../../../../lib/i18n'
import { Button, ConfirmDialog, Drawer, FieldRow } from '../../ui'

interface Props {
  /** The open event (live accessor, so an ack/link update re-renders it). */
  event: Accessor<DetectionEvent | undefined>
  open: boolean
  onClose: () => void
  hasPrev?: boolean
  hasNext?: boolean
  onPrev?: () => void
  onNext?: () => void
  /** Viewer role: ack stays available (a reader's act); delete does not. */
  readOnly?: boolean
  onAck: (event: DetectionEvent, acknowledged: boolean) => void
  /** Fires after the built-in confirm; the parent performs the delete. */
  onDelete: (event: DetectionEvent) => void
}

function Row(props: { label: string; children: JSX.Element }) {
  return (
    <FieldRow label={props.label}>
      <span class="nx-event-detail-value">{props.children}</span>
    </FieldRow>
  )
}

/**
 * One event, in full: the snapshot at trigger size, every diagnostic the
 * wire carries (detector metric, gate verdict and reason, label scores,
 * motion cells/threshold/duration), the linked media, and the triage
 * verbs. Prev/next walk the caller's filtered, loaded list.
 */
export default function EventDetail(props: Props) {
  const [confirmDelete, setConfirmDelete] = createSignal(false)

  const event = () => props.event()
  const valueLabel = () => {
    const current = event()
    return current ? eventValueLabel(current) : null
  }
  const scores = () => {
    const current = event()
    if (!current?.labelScores) return null
    const entries = Object.entries(current.labelScores)
    return entries.length > 0 ? entries.map(([label, score]) => `${label} ${score.toFixed(2)}`).join(' · ') : null
  }
  const duration = () => (event()?.durationMs != null ? formatDuration(event()!.durationMs!) : null)

  return (
    <Drawer open={props.open} onClose={props.onClose} title={t('events.detailTitle')} class="nx-event-detail">
      <Show when={event()}>
        {(current) => (
          <div class="nx-event-detail-body">
            <div class="nx-event-detail-nav">
              <Button size="sm" variant="ghost" disabled={props.hasPrev !== true} onClick={() => props.onPrev?.()} ariaLabel={t('events.prevEvent')}>
                ‹ {t('events.prevEvent')}
              </Button>
              <Button size="sm" variant="ghost" disabled={props.hasNext !== true} onClick={() => props.onNext?.()} ariaLabel={t('events.nextEvent')}>
                {t('events.nextEvent')} ›
              </Button>
            </div>

            <Show when={current().snapshotJpegBase64}>
              <Show
                when={current().photoId}
                fallback={
                  <img
                    class="nx-event-detail-img"
                    alt={t('events.snapshotAlt', { type: current().type })}
                    src={`data:image/jpeg;base64,${current().snapshotJpegBase64}`}
                    loading="lazy"
                  />
                }
              >
                {/* The saved photo stands behind the snapshot: the picture
                    itself is the way to it, as the row thumbnail is. */}
                <button
                  type="button"
                  class="nx-event-detail-img-btn"
                  onClick={() => openPhoto(current())}
                  aria-label={t('events.viewPhoto')}
                  data-tooltip={t('events.viewPhoto')}
                >
                  <img
                    class="nx-event-detail-img"
                    alt={t('events.snapshotAlt', { type: current().type })}
                    src={`data:image/jpeg;base64,${current().snapshotJpegBase64}`}
                    loading="lazy"
                  />
                </button>
              </Show>
            </Show>

            <Row label={t('events.typeLabel')}>{eventTypeLabel(current().type)}</Row>
            <Row label={t('events.fieldTime')}>
              <span class="nx-mono">{formatMoment(current().timestampMs)}</span>
            </Row>
            <Show when={valueLabel()}>
              <Row label={t('events.valueLabel')}>{valueLabel()}</Row>
            </Show>
            <Show when={current().zones.length > 0}>
              <Row label={t('events.zones')}>{current().zones.join(' · ')}</Row>
            </Show>
            <Show when={eventLabels(current()).length > 0}>
              <Row label={t('events.labelScores')}>{scores() ?? eventLabels(current()).join(' · ')}</Row>
            </Show>
            <Row label={t('events.actions')}>
              <Show when={current().dispatchedActions.length > 0} fallback={<span>{t('events.noActions')}</span>}>
                {orderedActions(current().dispatchedActions).map(actionLabel).join(' · ')}
              </Show>
            </Row>
            <Show when={current().gateOutcome}>
              <Row label={t('events.gateOutcome')}>{current().gateOutcome}</Row>
            </Show>
            <Show when={current().gateReason}>
              <Row label={t('events.gateReason')}>{current().gateReason}</Row>
            </Show>
            <Show when={current().changedCells != null}>
              <Row label={t('events.changedCells')}>{current().changedCells}</Row>
            </Show>
            <Show when={current().peakChangedCells != null}>
              <Row label={t('events.peakChangedCells')}>{current().peakChangedCells}</Row>
            </Show>
            <Show when={current().threshold != null}>
              <Row label={t('events.threshold')}>{current().threshold}</Row>
            </Show>
            <Show when={duration()}>
              <Row label={t('events.duration')}>{duration()}</Row>
            </Show>
            <Row label={t('events.source')}>{current().source}</Row>
            <Row label={t('events.eventId')}>
              <span class="nx-mono nx-event-detail-id">{current().id}</span>
            </Row>
            <Show
              when={current().acknowledgedAtMs != null}
              fallback={
                <Row label={t('events.read.unread')}>
                  <span class="nx-event-detail-unread">●</span>
                </Row>
              }
            >
              <Row label={t('events.read.read')}>
                {t('events.ackedAt', { time: formatMoment(current().acknowledgedAtMs!) })}
              </Row>
            </Show>

            <Show when={eventClips(current()).length > 0}>
              <div class="nx-event-detail-media">
                <For each={eventClips(current())}>
                  {(clip, index) => (
                    <Button size="sm" variant="secondary" onClick={() => openClip(clip)}>
                      {eventClips(current()).length > 1
                        ? `${t('events.viewClipN', { n: index() + 1 })} — ${clip.clipFileName}`
                        : `${t('events.viewClip')} — ${clip.clipFileName}`}
                    </Button>
                  )}
                </For>
              </div>
            </Show>
            <Show when={current().photoId}>
              <div class="nx-event-detail-media">
                <Button size="sm" variant="secondary" onClick={() => openPhoto(current())}>
                  {t('events.viewPhoto')}
                  {current().photoFileName ? ` — ${current().photoFileName}` : ''}
                </Button>
              </div>
            </Show>

            <div class="nx-event-detail-actions">
              <Show
                when={current().acknowledgedAtMs != null}
                fallback={
                  <Button size="sm" variant="primary" onClick={() => props.onAck(current(), true)}>
                    {t('events.ack')}
                  </Button>
                }
              >
                <Button size="sm" variant="secondary" onClick={() => props.onAck(current(), false)}>
                  {t('events.unack')}
                </Button>
              </Show>
              <Show when={props.readOnly !== true}>
                <Button size="sm" variant="danger-soft" onClick={() => setConfirmDelete(true)}>
                  {t('events.deleteEvent')}
                </Button>
              </Show>
            </div>
          </div>
        )}
      </Show>

      <ConfirmDialog
        open={confirmDelete()}
        title={t('events.deleteEvent')}
        message={t('events.deleteEventConfirm')}
        danger
        onConfirm={() => {
          const current = event()
          setConfirmDelete(false)
          if (current) props.onDelete(current)
        }}
        onClose={() => setConfirmDelete(false)}
      />
    </Drawer>
  )
}
