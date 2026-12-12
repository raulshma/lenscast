// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import StreamPreview from './StreamPreview'
import { tapToFocus } from '../api/client'
import { previewActionsModeStore } from '../lib/previewActionsMode'
import { streamStatsOverlayStore } from '../lib/streamStatsOverlay'
import { resetMotionOverlayStoreForTests } from '../lib/motionOverlayStore'
import { previewFullscreenActive, requestFullscreenToggle, resetFullscreenBridgeForTests } from '../lib/fullscreenBridge'
import { STREAM_TOGGLE_NOTICE_MS, announceStreamToggle, resetStreamToggleNoticeForTests } from '../lib/streamToggleNotice'
import { en } from '../i18n/en'
import type { PlayerMode } from '../video/playerLadder'

// The monitoring deck (issue #40): StreamPreview's `monitor` mode — what a
// read-only viewer session gets. Six labelled keys a viewer can use and
// nothing of the operator's (no shutter, no stream lanes, no motion switch,
// no URL bars, no tap-to-focus), and a Snap that only downloads. With the
// prop absent the preview is exactly what it was (StreamPreview.compact /
// .zoom / .fullscreen pin that deck; the operator half of each pair below is
// the control). One gesture is now shared by both decks (issue #41): a
// double tap or double-click toggles full screen instead of zooming, and
// the F key asks for the same through a bridge. jsdom has no fullscreen or
// touch primitives: the request is stubbed like StreamPreview.fullscreen
// does, and touches are bare events carrying the two lists useZoomable reads.

vi.mock('../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/client')>()),
  tapToFocus: vi.fn(async () => {}),
}))

function renderDeck(
  opts: {
    live?: boolean
    monitor?: boolean
    compactActions?: boolean
    /** The device reports the camera blocked under lock. */
    blocked?: boolean
  } = {},
) {
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>('mjpeg')
  const [live] = createSignal(opts.live ?? false)
  const status = () =>
    ({
      cameraBlockedByLock: opts.blocked === true,
      streaming: {
        isActive: live(),
        webStreamingEnabled: true,
        webStreamingActive: live(),
        url: live() ? '/stream' : undefined,
      },
    }) as any
  const props = {
    status,
    previewVisible: () => live(),
    streamNonce: () => 0,
    streamActionLoading: () => false,
    isRecording: () => false,
    captureMsg: () => '',
    liveAudioStatus: () => 'idle' as const,
    recordingTimer: { formatElapsed: () => '00:00' },
    playerMode,
    setPlayerMode,
    handleCapture: () => {},
    handleStartWebStream: () => {},
    handleStopWebStream: () => {},
    handleStartRtspStream: () => {},
    handleStopRtspStream: () => {},
    setPreviewVisible: () => {},
    connectionLost: () => false,
    monitor: opts.monitor,
    compactActions: opts.compactActions,
  }
  const utils = render(() => <StreamPreview {...props} />)
  return utils
}

const bar = () => document.querySelector('.preview-actions')!
const keys = () => [...document.querySelectorAll('.preview-actions-left .action-btn')]
const labels = () => keys().map((key) => key.textContent?.trim())
const container = () => document.querySelector('.preview-container') as HTMLElement
const atRest = /^translate\(0px(?:, 0px)?\) scale\(1\)$/
const pictureTransform = () => (container().querySelector('.preview-img') as HTMLElement).style.transform

const DECK_KEYS = ['Preview: MJPEG', 'Stats: AUTO', en['preview.fullscreen'], en['preview.snap'], en['preview.share'], en['preview.talk']]

function installFullscreen() {
  const requestFullscreen = vi.fn(function (this: Element) {
    return Promise.resolve()
  })
  Object.defineProperty(Element.prototype, 'requestFullscreen', {
    configurable: true,
    writable: true,
    value: requestFullscreen,
  })
  return requestFullscreen
}

type Finger = [number, number]
const finger = ([clientX, clientY]: Finger) => ({ clientX, clientY })

/** jsdom has no Touch constructor: a bare event carrying the two lists the hook reads. */
function touch(target: Element, type: string, active: Finger[], changed: Finger[] = active) {
  const event = new Event(type, { bubbles: true, cancelable: true }) as TouchEvent
  Object.defineProperty(event, 'touches', { value: active.map(finger) })
  Object.defineProperty(event, 'changedTouches', { value: changed.map(finger) })
  target.dispatchEvent(event)
}

/** Two quick taps in place, on the real clock — the events land moments apart. */
function doubleTap(target: Element) {
  const spot: Finger = [100, 100]
  touch(target, 'touchstart', [spot])
  touch(target, 'touchend', [], [spot])
  touch(target, 'touchstart', [spot])
  touch(target, 'touchend', [], [spot])
}

beforeEach(() => {
  localStorage.removeItem('lenscast.previewActions')
  previewActionsModeStore().set('compact')
  streamStatsOverlayStore().set('auto')
  resetMotionOverlayStoreForTests()
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  delete (Element.prototype as any).requestFullscreen
  delete (window as any).isSecureContext
  delete (navigator as any).wakeLock
  delete (URL as any).createObjectURL
  delete (URL as any).revokeObjectURL
})

describe('the keys a viewer can use', () => {
  it('the deck is six keys, each with its text label beside the icon', () => {
    renderDeck({ live: true, monitor: true })
    expect(labels()).toEqual(DECK_KEYS)
    for (const key of keys()) expect(key.querySelector('span')?.textContent, key.outerHTML).toBeTruthy()
    // No groups to divide: the dividers went with the operator's keys.
    expect(document.querySelectorAll('.preview-actions .preview-actions-divider')).toHaveLength(0)
  })

  it('none of the operator keys is offered', () => {
    renderDeck({ live: true, monitor: true })
    expect(document.querySelector('#capture-btn')).toBeNull()
    expect(document.querySelector('.preview-actions-toggle')).toBeNull()
    expect(document.body.textContent).not.toContain(en['preview.stopWeb'])
    expect(document.body.textContent).not.toContain(en['preview.rtspStream'])
    expect(document.body.textContent).not.toContain(en['motion.overlay.label'])
  })

  it('the operator deck is what it was', () => {
    renderDeck({ live: true })
    expect(keys()).toHaveLength(10)
    expect(document.querySelector('#capture-btn')).not.toBeNull()
    // On air the web lane reads as its stop key; RTSP, off, as its start key.
    expect(document.body.textContent).toContain(en['preview.stopWeb'])
    expect(document.body.textContent).toContain(en['preview.rtspStream'])
    expect(document.body.textContent).toContain(en['motion.overlay.label'])
  })

  it('each key speaks data-tooltip with a matching aria-label, and no native title', () => {
    renderDeck({ live: true, monitor: true })
    const controls = [...document.querySelectorAll('.preview-actions .action-btn')]
    expect(controls).toHaveLength(6)
    for (const key of controls) {
      expect(key.getAttribute('data-tooltip'), key.outerHTML).toBeTruthy()
      expect(key.getAttribute('aria-label')).toBe(key.getAttribute('data-tooltip'))
      expect(key.hasAttribute('title')).toBe(false)
    }
  })

  it('the deck wins over the icon-first skin, even when a host passes both', () => {
    renderDeck({ live: true, monitor: true, compactActions: true })
    expect(labels()).toEqual(DECK_KEYS)
    // No icon-only keys, and no label-mode toggle to reach them.
    expect(bar().classList.contains('preview-actions-compact')).toBe(false)
    expect(document.querySelector('.preview-actions-toggle')).toBeNull()
  })

  it('the section and the bar carry the deck classes, and only the deck', () => {
    renderDeck({ live: true, monitor: true })
    expect(document.querySelector('.preview-section')!.classList.contains('preview-section-monitor')).toBe(true)
    expect(bar().classList.contains('preview-actions-monitor')).toBe(true)
    cleanup()
    renderDeck({ live: true })
    expect(document.querySelector('.preview-section')!.classList.contains('preview-section-monitor')).toBe(false)
    expect(bar().classList.contains('preview-actions-monitor')).toBe(false)
  })
})

describe('a viewer writes nothing', () => {
  it('Snap downloads the high-res frame and never asks the device to save it', () => {
    vi.useFakeTimers({ now: new Date(2026, 11, 11, 23, 3, 17) })
    renderDeck({ live: true, monitor: true })
    const snap = document.querySelector('#snapshot-btn') as HTMLAnchorElement
    expect(snap.getAttribute('href')).toBe('/snapshot?highres=1')
    expect(snap.getAttribute('target')).toBe('_blank')
    expect(snap.getAttribute('rel')).toBe('noopener noreferrer')
    // A download, not a tab with a picture in it: the device sends the
    // capture inline, so a link without the attribute only opens it. The
    // name is stamped as the key is pressed, like a shared snapshot's.
    expect(snap.hasAttribute('download')).toBe(false)
    fireEvent.click(snap)
    expect(snap.getAttribute('download')).toBe('SNAP_20261211_230317.jpg')
    vi.setSystemTime(new Date(2026, 11, 11, 23, 4, 59))
    fireEvent.click(snap)
    expect(snap.getAttribute('download')).toBe('SNAP_20261211_230459.jpg')
  })

  it('the operator Snap still saves to the gallery, and opens the capture', () => {
    renderDeck({ live: true })
    const snap = document.querySelector('#snapshot-btn') as HTMLAnchorElement
    expect(snap.getAttribute('href')).toBe('/snapshot?highres=1&save=1')
    fireEvent.click(snap)
    expect(snap.hasAttribute('download')).toBe(false)
  })

  it('Share fetches the same no-save route', async () => {
    // Off air: the only fetch in play is the one the click makes.
    const fetchSnapshot = vi.fn(async (_url: string) => ({ ok: true, blob: async () => new Blob(['jpeg'], { type: 'image/jpeg' }) }))
    vi.stubGlobal('fetch', fetchSnapshot)
    Object.defineProperty(URL, 'createObjectURL', { configurable: true, writable: true, value: () => 'blob:snapshot' })
    Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, writable: true, value: () => {} })
    const clicks = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    renderDeck({ monitor: true })

    fireEvent.click(document.querySelector('#share-snapshot-btn')!)
    await vi.waitFor(() => expect(clicks).toHaveBeenCalledTimes(1))
    expect(fetchSnapshot).toHaveBeenCalledTimes(1)
    expect(fetchSnapshot.mock.calls[0][0]).toBe('/snapshot?highres=1')
  })

  it('a tap on the picture never asks the camera to focus', () => {
    renderDeck({ live: true, monitor: true })
    fireEvent.click(container().querySelector('img.preview-img')!)
    expect(tapToFocus).not.toHaveBeenCalled()
    cleanup()
    // The operator's deck keeps its tap-to-focus.
    renderDeck({ live: true })
    fireEvent.click(container().querySelector('img.preview-img')!)
    expect(tapToFocus).toHaveBeenCalledTimes(1)
  })

  it('the stream URL bars are not rendered', () => {
    renderDeck({ live: true, monitor: true })
    expect(document.querySelectorAll('.stream-url-bar')).toHaveLength(0)
    cleanup()
    renderDeck({ live: true })
    expect(document.querySelectorAll('.stream-url-bar')).toHaveLength(1)
  })
})

describe('the stream-off placeholder', () => {
  it('says who starts the stream — never "click Web Stream"', () => {
    renderDeck({ monitor: true })
    expect(document.body.textContent).toContain(en['viewer.streamOffHint'])
    expect(document.body.textContent).not.toContain(en['preview.hint.web'])
  })

  it('keeps the blocked-by-lock hint, which is the truth in that state', () => {
    renderDeck({ monitor: true, blocked: true })
    expect(document.body.textContent).toContain(en['preview.hint.blockedByLock'])
    expect(document.body.textContent).not.toContain(en['viewer.streamOffHint'])
  })

  it('the operator placeholder is what it was', () => {
    renderDeck()
    expect(document.body.textContent).toContain(en['preview.hint.web'])
    expect(document.body.textContent).not.toContain(en['viewer.streamOffHint'])
  })
})

describe('double tap and double-click toggle full screen', () => {
  beforeEach(() => {
    Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true })
  })

  it('a double tap on the picture requests full screen — and the dblclick behind it is swallowed', async () => {
    const requestFullscreen = installFullscreen()
    renderDeck({ live: true, monitor: true })

    doubleTap(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
    // The browser re-reports the same gesture: nothing fires twice.
    fireEvent.dblClick(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
    // The request resolved: the in-container exit appeared.
    await vi.waitFor(() => expect(document.querySelector('.preview-fullscreen-exit')).not.toBeNull())
  })

  it('a mouse double-click is the same gesture, not a zoom', () => {
    const requestFullscreen = installFullscreen()
    renderDeck({ live: true, monitor: true })

    fireEvent.dblClick(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
    expect(pictureTransform()).toMatch(atRest)
  })

  it('a magnified picture comes back to the full frame first; the next one goes full screen', () => {
    const requestFullscreen = installFullscreen()
    renderDeck({ live: true, monitor: true })

    fireEvent.wheel(container(), { deltaY: -100 })
    expect(pictureTransform()).toContain('scale(1.15)')

    fireEvent.dblClick(container())
    expect(pictureTransform()).toMatch(atRest)
    expect(requestFullscreen).not.toHaveBeenCalled()

    fireEvent.dblClick(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
  })

  it('the operator deck makes the same gesture (issue #41): a double tap and a double-click go full screen, not into zoom', () => {
    const requestFullscreen = installFullscreen()
    renderDeck({ live: true })

    doubleTap(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
    expect(pictureTransform()).toMatch(atRest)
    // The dblclick the browser synthesizes behind the tap pair is swallowed.
    fireEvent.dblClick(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)

    // And the request resolved: the in-container exit appeared.
    vi.waitFor(() => expect(document.querySelector('.preview-fullscreen-exit')).not.toBeNull())
  })

  it('on the operator deck too a magnified picture comes back to the full frame first', () => {
    const requestFullscreen = installFullscreen()
    renderDeck({ live: true })

    fireEvent.wheel(container(), { deltaY: -100 })
    expect(pictureTransform()).toContain('scale(1.15)')

    fireEvent.dblClick(container())
    expect(pictureTransform()).toMatch(atRest)
    expect(requestFullscreen).not.toHaveBeenCalled()

    fireEvent.dblClick(container())
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
  })

  it('one tap on the operator picture still focuses the camera there', () => {
    renderDeck({ live: true })
    vi.mocked(tapToFocus).mockClear()
    fireEvent.click(container().querySelector('img.preview-img')!)
    expect(tapToFocus).toHaveBeenCalledTimes(1)
    // The second click of a double-click is half of the full-screen gesture,
    // not another tap: the first click already focused.
    fireEvent.click(container().querySelector('img.preview-img')!, { detail: 2 })
    expect(tapToFocus).toHaveBeenCalledTimes(1)
  })

  it('the gesture belongs to the picture: a double-click on something riding above it is no full-screen gesture', () => {
    const requestFullscreen = installFullscreen()
    renderDeck({ live: true })
    const rider = document.createElement('div')
    rider.dataset.testid = 'overlay'
    container().append(rider)

    fireEvent.dblClick(rider)
    expect(requestFullscreen).not.toHaveBeenCalled()
    expect(pictureTransform()).toMatch(atRest)

    // A tap pair begun on the overlay is no pair either.
    touch(rider, 'touchstart', [[100, 100]])
    touch(rider, 'touchend', [], [[100, 100]])
    touch(rider, 'touchstart', [[100, 100]])
    touch(rider, 'touchend', [], [[100, 100]])
    expect(requestFullscreen).not.toHaveBeenCalled()
  })
})

describe('the F key asks through the bridge (issue #41)', () => {
  beforeEach(() => {
    resetFullscreenBridgeForTests()
    Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true })
  })

  afterEach(() => {
    // After the preview is gone: a counter reset under a mounted preview
  // would be one more request to it.
    cleanup()
    resetFullscreenBridgeForTests()
    delete (document as any).fullscreenElement
    delete (document as any).exitFullscreen
  })

  it('each request the bridge counts is one full-screen toggle on the mounted preview', async () => {
    const requestFullscreen = installFullscreen()
    const exitFullscreen = vi.fn(async () => {})
    Object.defineProperty(document, 'exitFullscreen', { configurable: true, writable: true, value: exitFullscreen })
    renderDeck({ live: true })

    requestFullscreenToggle()
    await vi.waitFor(() => expect(requestFullscreen).toHaveBeenCalledTimes(1))
    // The preview reports its state back: the app knows only the container shows.
    await vi.waitFor(() => expect(previewFullscreenActive()).toBe(true))

    Object.defineProperty(document, 'fullscreenElement', { configurable: true, get: () => container() })
    requestFullscreenToggle()
    await vi.waitFor(() => expect(exitFullscreen).toHaveBeenCalledTimes(1))
    await vi.waitFor(() => expect(previewFullscreenActive()).toBe(false))
    expect(requestFullscreen).toHaveBeenCalledTimes(1)
  })

  it('mounting the preview answers nothing: requests made before it existed are not toggles', () => {
    const requestFullscreen = installFullscreen()
    requestFullscreenToggle()
    requestFullscreenToggle()
    renderDeck({ live: true })
    expect(requestFullscreen).not.toHaveBeenCalled()
  })

  it('the preview leaving resets the state it reported', async () => {
    installFullscreen()
    const view = renderDeck({ live: true })
    requestFullscreenToggle()
    await vi.waitFor(() => expect(previewFullscreenActive()).toBe(true))
    view.unmount()
    expect(previewFullscreenActive()).toBe(false)
  })
})

describe('a stream toggle made by key is answered inside the container', () => {
  beforeEach(() => resetFullscreenBridgeForTests())

  afterEach(() => {
    cleanup()
    resetFullscreenBridgeForTests()
    resetStreamToggleNoticeForTests()
  })

  // The toggle's own element: the container's full-screen degradation hint
  // wears the same styling class and can be on screen at the same time.
  const answer = () => document.querySelector('.preview-container .stream-toggle-notice-overlay') as HTMLElement

  it('nothing is said while there is nothing to say', () => {
    renderDeck({ live: true })
    expect(answer().hidden).toBe(true)
    expect(answer().textContent).toBe('')
  })

  it('outside full screen the container stays quiet — the toast at the app edge says it there', async () => {
    renderDeck({ live: true })
    announceStreamToggle('rtmp', true)
    await vi.waitFor(() => expect(answer().textContent).toBe('RTMP stream: ON'))
    expect(answer().hidden).toBe(true)
  })

  it('in full screen the container says it: that is all that is on screen', async () => {
    installFullscreen()
    renderDeck({ live: true })
    requestFullscreenToggle()
    await vi.waitFor(() => expect(previewFullscreenActive()).toBe(true))
    announceStreamToggle('web', false)
    await vi.waitFor(() => expect(answer().textContent).toBe('Web stream: OFF'))
    expect(answer().hidden).toBe(false)
  })

  it('the answer goes away by itself', async () => {
    vi.useFakeTimers()
    try {
      installFullscreen()
      renderDeck({ live: true })
      requestFullscreenToggle()
      await vi.advanceTimersByTimeAsync(0)
      expect(previewFullscreenActive()).toBe(true)
      announceStreamToggle('rtsp', true)
      await vi.advanceTimersByTimeAsync(0)
      expect(answer().hidden).toBe(false)
      await vi.advanceTimersByTimeAsync(STREAM_TOGGLE_NOTICE_MS - 1)
      expect(answer().hidden).toBe(false)
      await vi.advanceTimersByTimeAsync(1)
      expect(answer().hidden).toBe(true)
    } finally {
      vi.useRealTimers()
    }
  })
})

// ══ The deck, as written ═══════════════════════════════════════════════
// jsdom lays nothing out, so the deck's place — the keys above the picture,
// the labels on a phone, the full rows — is pinned where it is written:
// styles/next/views/monitor.css.

interface CssRule {
  selector: string
  body: string
}

/** Every rule of a stylesheet, with its comments stripped. */
function rules(css: string): CssRule[] {
  return [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((match) => ({
    selector: match[1].trim(),
    body: match[2],
  }))
}

describe('the deck, as written in monitor.css', () => {
  const read = (file: string) => readFileSync(resolve(process.cwd(), file), 'utf8')
  const css = read('src/styles/next/views/monitor.css').replace(/\/\*[\s\S]*?\*\//g, '')
  const deck = rules(css)
  const rule = (selector: string): string => {
    const found = deck.find((candidate) => candidate.selector === selector)
    expect(found, `no rule for ${selector} in monitor.css`).toBeDefined()
    return found!.body
  }
  const ROW = "[data-ui='next'] .preview-actions.preview-actions-monitor .preview-actions-left"

  it('is bundled with the dashboard stylesheets', () => {
    expect(read('src/App.css')).toContain('@import "./styles/next/views/monitor.css";')
  })

  it('every rule stays inside the next skin: nothing can reach the classic UI', () => {
    expect(deck.length).toBeGreaterThanOrEqual(5)
    for (const { selector } of deck) {
      expect(selector.split(',').every((part) => part.trim().startsWith("[data-ui='next']")), selector).toBe(true)
    }
  })

  it('the keys paint above the picture', () => {
    expect(rule("[data-ui='next'] .preview-section.preview-section-monitor > .preview-actions")).toMatch(/order:\s*-1/)
  })

  it('the picture takes all the room the keys leave, and owns every touch', () => {
    const stage = rule("[data-ui='next'] .preview-section.preview-section-monitor > .preview-container")
    expect(stage).toMatch(/min-height:\s*0/)
    expect(stage).toMatch(/touch-action:\s*none/)
  })

  it('the labels survive the phone-width strip', () => {
    expect(rule("[data-ui='next'] .preview-actions.preview-actions-monitor .action-btn span")).toMatch(/display:\s*inline/)
  })

  it('the keys sit in full rows: a centred grid, six columns on a wide stage', () => {
    const row = rule(ROW)
    expect(row).toMatch(/display:\s*grid/)
    expect(row).toMatch(/grid-template-columns:\s*repeat\(6,\s*auto\)/)
    expect(row).toMatch(/justify-content:\s*center/)
  })

  it('the columns step down with the stage — three, then two, the narrower range written last', () => {
    const range = (edge: string) =>
      new RegExp(`@media \\(max-width: ${edge}\\) \\{\\s*${ROW.replace(/[.='[\]]/g, '\\$&')} \\{([^}]*)\\}`).exec(css)
    const three = range('959px')
    const two = range('599px')
    expect(three, 'no three-column range in monitor.css').not.toBeNull()
    expect(two, 'no two-column range in monitor.css').not.toBeNull()
    expect(three![1]).toMatch(/grid-template-columns:\s*repeat\(3,\s*auto\)/)
    expect(two![1]).toMatch(/grid-template-columns:\s*repeat\(2,\s*auto\)/)
    // On a phone both ranges match: the later rule is the one that holds.
    expect(css.indexOf(two![0])).toBeGreaterThan(css.indexOf(three![0]))
  })

  it('a long label folds inside its key — and a word never breaks', () => {
    const key = rule("[data-ui='next'] .preview-actions.preview-actions-monitor .action-btn")
    expect(key).toMatch(/white-space:\s*normal/)
    expect(key).toMatch(/height:\s*auto/)
    expect(key).toMatch(/min-height:\s*var\(--control-h-tall\)/)
    expect(key).toMatch(/justify-content:\s*center/)
    // `anywhere` would let a column shrink below its word (German's
    // "Schnappschuss" broke in half at 320px); `break-word` keeps the word
    // as the column's floor.
    expect(key).toMatch(/overflow-wrap:\s*break-word/)
    expect(key).not.toMatch(/overflow-wrap:\s*anywhere/)
  })

  it('the mini-player dock keeps its own say over the deck', () => {
    const docked = rule("[data-ui='next'] .nx-pip .preview-section.preview-section-monitor")
    expect(docked).toMatch(/padding:\s*0/)
    expect(docked).toMatch(/gap:\s*0/)
  })
})
