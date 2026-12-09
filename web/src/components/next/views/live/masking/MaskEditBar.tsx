import { Show } from 'solid-js'
import { t } from '../../../../../lib/i18n'
import type { AnyZoneEditSession } from '../../../../../lib/maskEditStore'
import { IconPlus } from '../../../../icons'
import { Button } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'

export interface MaskEditBarProps {
  /** The mounted editor's controller, of either kind. */
  session: AnyZoneEditSession
}

/**
 * The zone editor's command bar, above the Live stage while an edit is open.
 * On the left, what to do next — one contextual line, never a legend; on the
 * right, the two verbs the picture cannot carry: arm a draw, and finish.
 *
 * One bar serves both kinds (privacy masks, motion areas): every word comes
 * from the session's kind, and the inspector item is the kind's own entry
 * item (`masking.edit` / `security.edit`), so a host that hides one kind's
 * entry control does not take the other kind's bar with it.
 *
 * It keeps its `Mask` name: it was the masking editor's bar first, and the
 * motion editor is the same bar — not a second one.
 *
 * It owns nothing. Every state is read from the session and every change is
 * a session command, so the bar can never drift from the picture: it is the
 * same draft, the same selection, the same "armed" flag the layer draws.
 */
export default function MaskEditBar(props: MaskEditBarProps) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const session = props.session
  const messages = session.kind.messages
  const drawing = () => session.drawing()

  /** The one hint the moment calls for. Drawing outranks a selection: an armed crosshair is the state to explain. */
  const hint = (): { text: string; keys: boolean } => {
    if (drawing() && session.drawTool() === 'polygon') return { text: t(messages.drawPolygonHint), keys: false }
    if (drawing()) return { text: t(messages.drawHint), keys: false }
    if (session.selectedId() !== null) return { text: t(messages.hint), keys: true }
    if (session.zones().length > 0) return { text: t(messages.selectHint), keys: false }
    return { text: t(messages.drawHint), keys: false }
  }

  return (
    <SettingItem id={session.kind.itemIds.edit}>
    <div class="nx-mask-bar" role="region" aria-label={t(messages.title)}>
      <div class="nx-mask-bar-text">
        <span class="nx-mask-bar-title">{t(messages.title)}</span>
        {/* The hint changes as the operator acts; announced politely, never asserted. */}
        <span class="nx-mask-bar-hint" aria-live="polite">{hint().text}</span>
        {/* The keyboard lives on the picture, where there is room for it. */}
        <Show when={hint().keys}>
          <span class="nx-mask-bar-keys">{t(messages.keyHint)}</span>
        </Show>
      </div>
      <div class="nx-mask-bar-actions">
        <Button
          size="sm"
          variant={session.drawTool() === 'rect' ? 'toggled' : 'secondary'}
          ariaPressed={session.drawTool() === 'rect'}
          disabled={readOnly()}
          onClick={() => { if (!readOnly()) session.setDrawTool('rect') }}
        >
          {t(messages.rectTool)}
        </Button>
        <Button
          size="sm"
          variant={session.drawTool() === 'polygon' ? 'toggled' : 'secondary'}
          ariaPressed={session.drawTool() === 'polygon'}
          disabled={readOnly()}
          onClick={() => { if (!readOnly()) session.setDrawTool('polygon') }}
        >
          {t(messages.polygonTool)}
        </Button>
        <Show when={session.polygonDraft().length > 0}>
          <Button
            size="sm"
            variant="secondary"
            disabled={readOnly()}
            onClick={() => { if (!readOnly()) session.finishPolygon() }}
          >
            {t(messages.finishPolygon)}
          </Button>
        </Show>
        <Button
          size="sm"
          variant="secondary"
          disabled={readOnly()}
          onClick={() => { if (!readOnly()) session.addArea() }}
        >
          <IconPlus size={14} />
          {t(messages.addArea)}
        </Button>
        <Button
          size="sm"
          variant={drawing() ? 'toggled' : 'secondary'}
          ariaPressed={drawing()}
          disabled={readOnly()}
          onClick={() => { if (!readOnly()) session.toggleDrawing() }}
        >
          <IconPlus size={14} />
          {t(messages.addZone)}
        </Button>
        <Button
          size="sm"
          variant="primary"
          disabled={readOnly()}
          onClick={() => { if (!readOnly()) session.finish() }}
        >
          {t(messages.done)}
        </Button>
      </div>
    </div>
    </SettingItem>
  )
}
