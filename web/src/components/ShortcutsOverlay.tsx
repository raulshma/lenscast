import { For, Show, createEffect, createSignal, on, onCleanup } from 'solid-js'
import { SHORTCUT_ACTIONS, keyLabel, rebindVerdict } from '../lib/shortcuts'
import { shortcutStore } from '../lib/shortcutStore'
import { useEscapeToClose } from '../hooks/useEscapeToClose'
import { t } from '../lib/i18n'

/**
 * The keyboard-shortcut help overlay ('?' or the navbar button). A modal twin
 * of the gallery viewer styling: Escape or backdrop click closes. The rows
 * render from lib/shortcuts' action list over the keymap store's map, so the
 * overlay can never drift from what a key actually fires — and it is where
 * the keys are changed (issue #41): select a key, press the one you want.
 * The rules (what a key may be, what happens to the action that held it)
 * are lib/shortcuts'; this component owns only the listening and the saying.
 */
export default function ShortcutsOverlay(props: { onClose: () => void }) {
  const shortcuts = shortcutStore()
  const [notice, setNotice] = createSignal('')
  useEscapeToClose(() => props.onClose())

  // While a row waits for its key, a capture-phase listener on window takes
  // every keydown before any other handler — the global shortcuts' (so the
  // key being pressed does not also fire the action it still belongs to)
  // and this overlay's own Escape, which cancels the wait instead of
  // closing. It lives exactly as long as the wait does.
  createEffect(on(shortcuts.listening, (waiting) => {
    if (!waiting) return
    const onKeyDown = (e: KeyboardEvent) => {
      const verdict = rebindVerdict(e)
      if (verdict.kind === 'wait') return
      e.preventDefault()
      e.stopPropagation()
      if (verdict.kind === 'cancel') {
        shortcuts.cancelListening()
        setNotice(t('shortcuts.cancelled'))
        return
      }
      if (verdict.kind === 'modifier') {
        setNotice(t('shortcuts.invalidKey'))
        return
      }
      const result = shortcuts.commit(verdict.key)
      if (!result) {
        setNotice(t('shortcuts.invalidKey'))
        return
      }
      // The row itself shows the new key; the news is where the action that
      // held this key went — to the key being given up, or to none.
      const moved = result.displaced
      if (moved === null) {
        setNotice('')
        return
      }
      const movedTo = shortcuts.keymap()[moved]
      setNotice(
        movedTo === null
          ? t('shortcuts.unboundOwner', { action: t(`shortcuts.action.${moved}`) })
          : t('shortcuts.swapped', { action: t(`shortcuts.action.${moved}`), key: keyLabel(movedTo) }),
      )
    }
    window.addEventListener('keydown', onKeyDown, true)
    onCleanup(() => window.removeEventListener('keydown', onKeyDown, true))
  }))

  return (
    <div class="gallery-overlay" onClick={props.onClose}>
      <div class="shortcuts-modal" onClick={(e) => e.stopPropagation()}>
        <div class="gallery-header">
          <h2>{t('shortcuts.title')}</h2>
          <button class="navbar-icon-btn" onClick={props.onClose} title={t('common.close')} aria-label={t('shortcuts.closeAria')}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M18 6L6 18M6 6l12 12" />
            </svg>
          </button>
        </div>
        <div class="shortcuts-list" role="table" aria-label={t('shortcuts.title')}>
          <For each={SHORTCUT_ACTIONS}>
            {(action) => {
              const label = () => t(`shortcuts.action.${action}`)
              const key = () => shortcuts.keymap()[action]
              const listening = () => shortcuts.listening() === action
              return (
                <div class="shortcuts-row" role="row" data-shortcut={action}>
                  <span role="cell" class="shortcuts-key-cell">
                    <button
                      type="button"
                      class="shortcuts-key shortcuts-key-button"
                      classList={{ 'shortcuts-key-listening': listening(), 'shortcuts-key-unbound': key() === null }}
                      aria-label={t('shortcuts.rebindAria', { action: label() })}
                      onClick={() => {
                        setNotice('')
                        shortcuts.startListening(action)
                      }}
                    >
                      {listening() ? t('shortcuts.listening') : key() === null ? t('shortcuts.unbound') : keyLabel(key()!)}
                    </button>
                  </span>
                  <span class="shortcuts-label" role="cell">{label()}</span>
                  <span role="cell" class="shortcuts-remove-cell">
                    {/* help has no key to take away: it is the way back to this list */}
                    <Show when={action !== 'help'}>
                      <button
                        type="button"
                        class="shortcuts-remove"
                        disabled={key() === null || listening()}
                        aria-label={t('shortcuts.unbind', { action: label() })}
                        onClick={() => {
                          shortcuts.unbind(action)
                          setNotice('')
                        }}
                      >
                        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                          <path d="M18 6L6 18M6 6l12 12" />
                        </svg>
                      </button>
                    </Show>
                  </span>
                </div>
              )
            }}
          </For>
          <div class="shortcuts-row" role="row">
            <span role="cell" class="shortcuts-key-cell">
              <kbd class="shortcuts-key">Esc</kbd>
            </span>
            <span class="shortcuts-label" role="cell">{t('shortcuts.closeDialogs')}</span>
            <span role="cell" class="shortcuts-remove-cell" />
          </div>
        </div>
        <p class="shortcuts-notice" role="status">{notice()}</p>
        <div class="shortcuts-footer">
          <p class="shortcuts-hint">{t('shortcuts.rebindHint')}</p>
          <button
            type="button"
            class="shortcuts-reset"
            disabled={!shortcuts.isCustom() || shortcuts.listening() !== null}
            onClick={() => {
              shortcuts.reset()
              setNotice(t('shortcuts.resetDone'))
            }}
          >
            {t('shortcuts.reset')}
          </button>
        </div>
        <Show when={typeof navigator !== 'undefined' && !('ontouchstart' in navigator)}>
          <p class="shortcuts-hint">{t('shortcuts.hint')}</p>
        </Show>
      </div>
    </div>
  )
}
