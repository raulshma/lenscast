import { Show } from 'solid-js'
import type { JSX } from 'solid-js'
import { t } from '../../../lib/i18n'
import { IconClose } from '../../icons'
import IconButton from './IconButton'
import { useModalTrap } from './useModalTrap'

interface Props {
  open: boolean
  onClose: () => void
  title?: string
  class?: string
  children?: JSX.Element
}

/**
 * Right-edge slide-over for narrow viewports (the Live inspector on
 * tablets, detail panels on phones). Closes on scrim tap or the close
 * button.
 */
export default function Drawer(props: Props) {
  let panel: HTMLElement | undefined

  // trapBlocked preserves the deferral: while a modal scrim (a
  // ConfirmDialog above this drawer) exists, every key — Escape included —
  // is that dialog's to handle.
  useModalTrap(() => panel, {
    active: () => props.open,
    onEscape: () => props.onClose(),
    trapBlocked: () => document.querySelector('.nx-modal-scrim') !== null,
    preventDefaultOnEscape: true,
    target: 'document',
  })

  return (
    <Show when={props.open}>
      <div class="nx-drawer-scrim" onClick={props.onClose} />
      <aside
        ref={panel}
        class={`nx-drawer${props.class ? ` ${props.class}` : ''}`}
        role="dialog"
        aria-modal="true"
        aria-label={props.title}
      >
        <header class="nx-drawer-header">
          <span class="nx-panel-title">{props.title}</span>
          <IconButton label={t('common.close')} onClick={props.onClose}>
            <IconClose size={16} />
          </IconButton>
        </header>
        <div class="nx-drawer-body">{props.children}</div>
      </aside>
    </Show>
  )
}
