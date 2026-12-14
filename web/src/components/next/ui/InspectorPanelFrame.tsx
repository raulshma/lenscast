import type { Accessor, JSX } from 'solid-js'
import { Show } from 'solid-js'
import { t } from '../../../lib/i18n'
import type { WebUiSectionPlacementDto } from '../../../types'
import { IconChevronDown, IconChevronRight, IconMinus } from '../../icons'
import IconButton from './IconButton'
import { InspectorSectionContext } from './SettingItem'
import { inspectorSection, inspectorSectionTitle } from '../views/live/inspectorRegistry'

interface Props {
  /** The live placement for this frame's id. Reads stay reactive so an
      edit (collapse, hidden items, title) re-dresses the frame in place —
      the AnimatedInspectorStack never remounts it for one. */
  section: Accessor<WebUiSectionPlacementDto>
  readOnly: Accessor<boolean>
  onToggleCollapsed?: () => void
  onHide?: () => void
  children: JSX.Element
  emptyState?: JSX.Element
}

export default function InspectorPanelFrame(props: Props) {
  const definition = () => inspectorSection(props.section().sectionId)
  const title = () => {
    if (props.section().kind === 'custom') {
      return props.section().customTitle || t('next.inspector.configurator.pinnedControls')
    }
    const titleKey = inspectorSectionTitle(props.section().sectionId)
    return props.section().customTitle || (titleKey ? t(titleKey) : props.section().sectionId)
  }
  const allHidden = () => props.section().kind === 'custom'
    ? props.section().items.length === 0
    : (definition()?.itemIds.length ?? 0) > 0
      && definition()!.itemIds.every((id) => props.section().hiddenItems.includes(id))
  const hiddenItems = (): readonly string[] => props.section().hiddenItems
  const readOnly = (): boolean => props.readOnly()

  return (
    <div
      class="nx-inspector-frame"
      classList={{
        'nx-inspector-frame-collapsed': props.section().collapsed,
        'nx-inspector-frame-hidden': allHidden(),
      }}
      data-section-id={props.section().sectionId}
      /* The AnimatedInspectorStack keys frames by placement id — stable
         across content edits — while data-section-id stays the panel's
         section identity (what tests and tooling select on). */
      data-placement-id={props.section().id}
      aria-label={title()}
    >
      <InspectorSectionContext.Provider
        value={{
          hiddenItems,
          readOnly,
          title,
          allHidden,
          emptyState: props.emptyState,
          headerActions: (
            <div class="nx-inspector-frame-actions">
              <IconButton
                label={props.section().collapsed
                  ? t('next.inspector.section.expand', { title: title() })
                  : t('next.inspector.section.collapse', { title: title() })}
                size="sm"
                variant="ghost"
                tooltipEdge="right"
                ariaExpanded={!props.section().collapsed}
                disabled={props.readOnly() || !props.onToggleCollapsed}
                onClick={props.onToggleCollapsed}
              >
                <ShowCollapsedIcon collapsed={props.section().collapsed} />
              </IconButton>
              <Show when={props.onHide}>
                <IconButton
                  label={t('next.inspector.section.hide', { title: title() })}
                  size="sm"
                  variant="ghost"
                  tooltipEdge="right"
                  disabled={props.readOnly()}
                  onClick={props.onHide}
                >
                  <IconMinus size={14} />
                </IconButton>
              </Show>
            </div>
          ),
        }}
      >
        {props.children}
      </InspectorSectionContext.Provider>
    </div>
  )
}

function ShowCollapsedIcon(props: { collapsed: boolean }) {
  return props.collapsed ? <IconChevronRight size={14} /> : <IconChevronDown size={14} />
}
