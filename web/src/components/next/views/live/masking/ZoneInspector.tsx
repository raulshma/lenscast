import { For, Show, createSignal, createUniqueId, type Component } from 'solid-js'
import type { AnyEditableZone } from '../../../../../lib/zoneEditKind'
import { t } from '../../../../../lib/i18n'
import { IconChevronDown } from '../../../../icons'
import { Button, Empty, FieldRow, Panel, Switch, TextInput, ToggleField } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'
import type { ZoneEditSession } from './zoneEditSession'
import { GEOMETRY, PercentField, commitOnEnter, fromPercent, lateField, toPercent } from './zoneInspectorFields'
import { polygonBBox, zoneColor, zonePolygonsOf } from '../../../../../lib/maskingZonePolicy'

export interface ZoneInspectorProps<Z extends AnyEditableZone> {
  /** The mounted editor's controller. */
  session: ZoneEditSession<Z>
  /** What a list row shows after the zone's name — the masking kind's type badge. */
  rowBadge?: Component<{ zone: Z }>
  /**
   * The kind's own fields of the selected zone, between its on/off switch
   * and the fine-tune numbers — the masking kind's type and its parameter.
   * Absent for a kind whose zone carries nothing more (motion).
   */
  details?: Component<ZoneDetailsProps<Z>>
}

/** What the kind's own fields of the selected zone work from. */
export interface ZoneDetailsProps<Z extends AnyEditableZone> {
  /** The selected zone; null once it is gone. */
  zone: () => Z | null
  /** Applies the editable fields of `patch` to the selected zone. A no-op in a read-only host. */
  updateZone: (patch: Partial<Omit<Z, 'id'>>) => void
}

/**
 * The fields the shared inspector edits — the ones every kind of editable
 * zone carries, declared identically: a name, an on/off flag, and the
 * rectangle. An edit of them is sound for any kind, so this is the patch the
 * shared chrome builds; `session.updateZone` wants it as the kind's own
 * patch type, which the compiler cannot name through a type parameter, and
 * that widening is made once, in `updateZone`.
 */
interface SharedZoneFields {
  label?: string
  enabled?: boolean
  x?: number
  y?: number
  width?: number
  height?: number
}

/** A `SharedZoneFields` patch read as the kind's own patch — the widening described there. */
type SharedToKind<Z extends AnyEditableZone> = Partial<Omit<Z, 'id'>>

/**
 * The zone editor's inspector, in the Live view's inspector column while an
 * edit is open: the zones on the left of the operator's attention, and the
 * selected one's settings. One inspector for both kinds the stage can edit —
 * privacy masks and motion detection areas alike: every word and every item
 * id comes from the session's kind, so the two skins (MaskZoneInspector,
 * MotionZoneInspector) add only what their kind's zone carries beyond a
 * name, an on/off flag and a rectangle.
 *
 * Like the edit bar, it owns nothing — the list is the session's draft, the
 * selection is the session's, and every control is a session command. What
 * it adds is the part the picture cannot carry: names, and exact numbers
 * for a zone the hand cannot place precisely.
 *
 * Saves are the session's, one PUT per command, so this file is careful
 * about how many commands it issues: the switch commits on the change; the
 * label and the geometry fields go through `lateField`.
 */
export default function ZoneInspector<Z extends AnyEditableZone>(props: ZoneInspectorProps<Z>) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const session = props.session
  const messages = session.kind.messages
  const itemIds = session.kind.itemIds
  const zones = () => session.zones()

  return (
    <div class="nx-mask-inspector">
      {/* The master switch is the device's gate: with it off, no drawn zone
          does anything. The inspector leads with the reason and the one
          action — the kit's warning banner, amber at soft strength (the
          operator's-attention voice, not a fault). */}
      <SettingItem id={itemIds.master}>
      <Show when={!session.masterEnabled()}>
        <div class="nx-banner nx-banner-warning" role="status">
          <span class="nx-mask-warn-text">{t(messages.masterOff)}</span>
          <Button
            size="sm"
            variant="secondary"
            disabled={readOnly()}
            onClick={() => { if (!readOnly()) session.setMasterEnabled(true) }}
          >
            {t(messages.masterOffAction)}
          </Button>
        </div>
      </Show>
      </SettingItem>
      <SettingItem id={itemIds.zones}>
      <Panel title={t(messages.zonesTitle, { count: zones().length })}>
        <Show
          when={zones().length > 0}
          fallback={
            // The editor is open here — the wording that sends the operator
            // to "Edit zones" is the entry panel's, not this one's.
            <Empty title={t(messages.drawHint)} />
          }
        >
          <div class="nx-mask-zone-list">
            <For each={zones()}>
              {(zone, index) => {
                const selected = () => session.selectedId() === zone.id
                const name = () => zone.label || t(messages.zoneName, { n: index() + 1 })
                return (
                  <div
                    class="nx-mask-zone-row"
                    classList={{
                      'nx-mask-zone-row-selected': selected(),
                      'nx-mask-zone-row-disabled': !zone.enabled,
                    }}
                    data-zone-id={zone.id}
                    // The whole row selects — its highlight says so. The one
                    // exception is the switch: that click is the zone's
                    // on/off, and never moves the selection.
                    onClick={(e) => {
                      if ((e.target as Element).closest('.nx-switch')) return
                      session.select(zone.id)
                    }}
                  >
                    {/* The pick: the row's keyboard and screen-reader target.
                        Its click is the row's (a button's activation bubbles). */}
                    <button type="button" class="nx-mask-zone-pick" aria-pressed={selected()}>
                      <span class="nx-mask-zone-swatch" style={{ background: zoneColor(zone, index()) }} aria-hidden="true" />
                      <span class="nx-mask-zone-name">{name()}</span>
                      <Show when={props.rowBadge} keyed>
                        {(Badge) => <Badge zone={zone} />}
                      </Show>
                    </button>
                    {/* The switch is named for its zone, so turning a zone off
                        never has to move the selection to do it. */}
                    <Switch
                      checked={zone.enabled}
                      disabled={readOnly()}
                      ariaLabel={`${name()} · ${t(messages.enabled)}`}
                      onChange={(enabled) => {
                        if (!readOnly()) session.updateZone({ enabled } as SharedToKind<Z>, zone.id)
                      }}
                    />
                  </div>
                )
              }}
            </For>
          </div>
        </Show>
      </Panel>
      </SettingItem>

      <Show
        when={session.selectedId()}
        keyed
        fallback={
          // Zones but no selection: say how to pick one. With no zones the
          // empty state above has already said what to do.
          <Show when={zones().length > 0}>
            <p class="nx-mask-hint">{t(messages.selectHint)}</p>
          </Show>
        }
      >
        {(zoneId) => <ZoneDetails session={session} zoneId={zoneId} details={props.details} />}
      </Show>
    </div>
  )
}

// ── The selected zone ───────────────────────────────────────────────

/** Keyed by zone id (the Show above): one instance per selection, so every draft starts from the zone. */
function ZoneDetails<Z extends AnyEditableZone>(props: {
  session: ZoneEditSession<Z>
  zoneId: string
  details?: Component<ZoneDetailsProps<Z>>
}) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const session = props.session
  const messages = session.kind.messages
  const zone = () => session.zones().find((item) => item.id === props.zoneId) ?? null
  /** The kind's own edit of the selected zone — what the kind's own fields use. */
  const edit = (patch: Partial<Omit<Z, 'id'>>) => {
    if (!readOnly()) session.updateZone(patch, props.zoneId)
  }
  /** The same edit for the fields every kind carries: the widening SharedZoneFields describes, made once. */
  const updateZone = (patch: SharedZoneFields) => edit(patch as SharedToKind<Z>)
  const name = () => {
    const list = session.zones()
    const current = zone()
    return current ? current.label || t(messages.zoneName, { n: list.indexOf(current) + 1 }) : ''
  }
  /** The bounds the fine-tune fields speak for: the selected sub-region's. */
  const box = () => {
    const current = zone()
    if (!current) return null
    const ring = session.selectedPolygon()
    return (ring && polygonBBox(ring.points)) || current
  }
  const [fineTune, setFineTune] = createSignal(false)
  const gridId = createUniqueId()

  const label = lateField(
    () => zone()?.label ?? '',
    (value) => updateZone({ label: value }),
  )

  return (
    <SettingItem id={session.kind.itemIds.zones}>
    <Panel
      title={name()}
      actions={
        <Button
          size="sm"
          variant="danger-soft"
          disabled={readOnly()}
          onClick={() => { if (!readOnly()) session.removeZone(props.zoneId) }}
        >
          {t(messages.removeZone)}
        </Button>
      }
    >
      <FieldRow label={t(messages.label)}>
        <div class="nx-mask-field" onKeyDown={commitOnEnter}>
          <TextInput
            disabled={readOnly()}
            class="nx-mask-label-input"
            small
            value={label.draft()}
            placeholder={t(messages.labelPlaceholder)}
            onInput={label.edit}
            onBlur={label.flush}
            ariaLabel={t(messages.label)}
          />
        </div>
      </FieldRow>

      <ToggleField
        disabled={readOnly()}
        label={t(messages.enabled)}
        checked={zone()?.enabled}
        onChange={(enabled) => updateZone({ enabled })}
      />

      {/* The main zone's sub-regions (issue #36): pick one to move/drag its
          vertices, remove one, or draw another into this same zone. */}
      <Show when={zone()}>
        {(current) => {
          const rings = () => zonePolygonsOf(current())
          const ringSelected = (id: string) => session.selectedPolygonId() === id
          return (
            <Panel title={t(messages.areasTitle, { count: rings().length })}>
              <div class="nx-mask-zone-list">
                <For each={rings()}>
                  {(ring, ringIndex) => (
                    <div
                      class="nx-mask-area-row"
                      classList={{ 'nx-mask-zone-row-selected': ringSelected(ring.id) }}
                      data-polygon-id={ring.id}
                      onClick={(e) => {
                        if ((e.target as Element).closest('.nx-mask-area-remove')) return
                        session.selectPolygon(current().id, ring.id)
                      }}
                    >
                      <button type="button" class="nx-mask-zone-pick" aria-pressed={ringSelected(ring.id)}>
                        <span class="nx-mask-zone-name">#{ringIndex() + 1}</span>
                      </button>
                      <Button
                        size="sm"
                        variant="danger-soft"
                        class="nx-mask-area-remove"
                        disabled={readOnly()}
                        ariaLabel={t(messages.removeArea)}
                        onClick={() => { if (!readOnly()) session.removePolygon(ring.id) }}
                      >
                        {t(messages.removeArea)}
                      </Button>
                    </div>
                  )}
                </For>
              </div>
              <Button
                size="sm"
                variant="secondary"
                disabled={readOnly()}
                onClick={() => { if (!readOnly()) session.addArea() }}
              >
                {t(messages.addArea)}
              </Button>
            </Panel>
          )
        }}
      </Show>

      {/* What only this kind of zone carries: the masking kind's type and parameter. */}
      <Show when={props.details} keyed>
        {(Details) => <Details zone={zone} updateZone={edit} />}
      </Show>

      {/* Exact numbers, one deliberate interaction away: collapsed, because
          the picture is where a zone is placed. */}
      <button
        type="button"
        class="nx-mask-finetune"
        aria-expanded={fineTune()}
        aria-controls={gridId}
        onClick={() => setFineTune(!fineTune())}
      >
        <span class="nx-mask-finetune-chevron" classList={{ 'nx-mask-finetune-chevron-open': fineTune() }}>
          <IconChevronDown size={16} />
        </span>
        {t(messages.fineTune)}
      </button>
      <Show when={fineTune()}>
        <div class="nx-mask-grid" id={gridId} onKeyDown={commitOnEnter}>
          <For each={GEOMETRY}>
            {(field) => (
              <PercentField
                label={t(messages[field.key])}
                value={() => toPercent(box()?.[field.key] ?? 0)}
                min={field.min}
                max={field.max}
                disabled={readOnly()}
                onCommit={(percent) => {
                  if (readOnly()) return
                  const currentBox = box()
                  if (!currentBox) return
                  session.updatePolygonBbox({ ...currentBox, [field.key]: fromPercent(percent) })
                }}
              />
            )}
          </For>
        </div>
      </Show>
    </Panel>
    </SettingItem>
  )
}
