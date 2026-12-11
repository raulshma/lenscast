import { fireEvent } from '@solidjs/testing-library'

/**
 * Native-button keyboard activation, spelled out for jsdom.
 *
 * jsdom synthesizes no click from keyboard events, while a real browser
 * turns Enter-on-keydown and Space-on-keyup on a focused <button> into
 * exactly one click. These helpers fire the key events a browser receives
 * and then the single click it would synthesize — so a stray keydown
 * handler on the button would double-toggle here and fail, as it would in
 * a browser. Enter: focus, keydown, click. Space: focus, keydown, keyup,
 * click.
 */
export function pressEnter(el: HTMLElement) {
  el.focus()
  fireEvent.keyDown(el, { key: 'Enter' })
  fireEvent.click(el)
}

export function pressSpace(el: HTMLElement) {
  el.focus()
  fireEvent.keyDown(el, { key: ' ' })
  fireEvent.keyUp(el, { key: ' ' })
  fireEvent.click(el)
}
