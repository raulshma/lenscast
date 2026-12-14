import { createEffect, onCleanup } from 'solid-js'

/**
 * Focus return for a modal surface (the shared media viewer): the element
 * focused when the surface mounted takes focus back when it unmounts — the
 * same `previousFocus` rule useModalTrap applies to dialogs. The element must
 * still be in the document: a tile removed by a delete stays gone, and focus
 * simply stays where it was.
 *
 * The restore runs in cleanup, during the close itself. A caller that lands
 * focus elsewhere on close (the gallery handing it to its search box) runs
 * after and wins.
 */
export function useReturnFocus(): void {
  createEffect(() => {
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    onCleanup(() => {
      if (previous?.isConnected) previous.focus({ preventScroll: true })
    })
  })
}
