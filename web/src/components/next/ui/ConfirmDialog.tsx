import { Show } from 'solid-js'
import type { JSX } from 'solid-js'
import { t } from '../../../lib/i18n'
import Button from './Button'
import { useModalTrap } from './useModalTrap'

interface Props {
  open: boolean
  title: string
  message: JSX.Element
  /** Defaults to the localized common.confirm. */
  confirmLabel?: string
  /** Defaults to the localized common.cancel. */
  cancelLabel?: string
  /** Renders the confirm as the destructive action. */
  danger?: boolean
  /** True while the confirmed action runs: the confirm spins and Escape/scrim closes are blocked. */
  busy?: boolean
  /**
   * An optional gentler alternative action (the restart dialog's "soft
   * restart" beside the deep restart): rendered as a secondary button beside
   * the confirm so one dialog offers both intensities.
   */
  alternativeLabel?: string
  onAlternative?: () => void
  /**
   * An optional "remember this choice" checkbox (the inspector's don't-ask-
   * again for section hiding): rendered between the message and the actions
   * when a label is given. The dialog only displays the state — persisting
   * the choice belongs to the confirm handler.
   */
  rememberLabel?: string
  rememberChecked?: boolean
  onRememberChange?: (checked: boolean) => void
  onConfirm: () => void
  onClose: () => void
}

/**
 * The kit confirm: a small `.nx-modal` asking before a destructive action —
 * the themed, localized replacement for window.confirm (whose buttons render
 * in the browser's language, never the app's locale). Escape and the scrim
 * close it; while `busy` the dialog locks until the action settles.
 */
export default function ConfirmDialog(props: Props) {
  let dialog: HTMLDivElement | undefined

  useModalTrap(() => dialog, {
    active: () => props.open,
    onEscape: () => props.onClose(),
    escapeBlocked: () => props.busy === true,
    target: 'window',
  })

  return (
    <Show when={props.open}>
      <div class="nx-modal-scrim" onClick={() => { if (!props.busy) props.onClose() }}>
        <div
          ref={dialog}
          class="nx-modal nx-confirm"
          role="alertdialog"
          aria-modal="true"
          aria-label={props.title}
          onClick={(e) => e.stopPropagation()}
        >
          <div class="nx-confirm-body">
            <span class="nx-confirm-title">{props.title}</span>
            <span class="nx-confirm-message">{props.message}</span>
          </div>
          <Show when={props.rememberLabel}>
            <label class="nx-confirm-remember">
              <input
                type="checkbox"
                checked={props.rememberChecked === true}
                onChange={(e) => props.onRememberChange?.(e.currentTarget.checked)}
              />
              <span>{props.rememberLabel}</span>
            </label>
          </Show>
          <div class="nx-confirm-actions">
            <Button variant="secondary" disabled={props.busy} onClick={props.onClose}>
              {props.cancelLabel ?? t('common.cancel')}
            </Button>
            <Show when={props.alternativeLabel && props.onAlternative}>
              <Button variant="secondary" disabled={props.busy} onClick={props.onAlternative}>
                {props.alternativeLabel}
              </Button>
            </Show>
            <Button variant={props.danger ? 'danger' : 'primary'} loading={props.busy} onClick={props.onConfirm}>
              {props.confirmLabel ?? t('common.confirm')}
            </Button>
          </div>
        </div>
      </div>
    </Show>
  )
}
