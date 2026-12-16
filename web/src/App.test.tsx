// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { ShortcutHandlers, useKeyboardShortcuts } from './hooks/useKeyboardShortcuts'
import { useAppState } from './hooks/useAppState'
import { downloadUrl } from './lib/download'
import { fullscreenRequests, resetFullscreenBridgeForTests, setPreviewFullscreenActive } from './lib/fullscreenBridge'
import { DEFAULT_KEYMAP } from './lib/shortcuts'
import { resetShortcutStoreForTests, shortcutStore } from './lib/shortcutStore'
import { previewAdjustStore, resetPreviewAdjustStoreForTests } from './lib/previewAdjustStore'
import { closeMedia, openMedia, trackMediaViewerMount } from './lib/viewerStore'
import { TOGGLE_WAIT_MS, resetStreamToggleNoticeForTests } from './lib/streamToggleNotice'
import { resetGalleryOriginForTests } from './lib/galleryReturn'
import { hashRouter } from './lib/router'
import { streamStatsOverlayStore } from './lib/streamStatsOverlay'
import { uiModeStore } from './lib/uiMode'
import type { NextState } from './components/next/NextState'
import type { DeviceStatus } from './types'
import App from './App'

// The shell dispatcher (issue #40): which screen a session gets. The state
// and every shell are stubbed to markers — App owns nothing else — so what
// is under test is the policy: the role outranks the stored UI mode, the next
// skin follows the viewer shell while the stored choice stands untouched,
// and the write shortcuts sit a viewer session out.
//
// The keys issue #41 asks for — M on the RTMP lane, F for full screen, U to
// switch consoles, and the on-screen answer to a toggle made by key — are
// the same shape: the handlers are captured straight from the hook, the
// status is a signal the test flips, and the answer is read off the DOM.

let handlers: ShortcutHandlers = {}
let hookOptions: NonNullable<Parameters<typeof useKeyboardShortcuts>[1]> = {}
vi.mock('./hooks/useKeyboardShortcuts', () => ({
  useKeyboardShortcuts: (next: ShortcutHandlers, options: NonNullable<Parameters<typeof useKeyboardShortcuts>[1]> = {}) => {
    handlers = next
    hookOptions = options
  },
}))
vi.mock('./hooks/useAppState', () => ({ useAppState: vi.fn() }))
vi.mock('./lib/download', async (importOriginal) => ({
  ...(await importOriginal<typeof import('./lib/download')>()),
  downloadUrl: vi.fn(),
}))
vi.mock('./components/LoginScreen', () => ({ default: () => <div data-shell="login-classic" /> }))
vi.mock('./components/legacy/LegacyShell', () => ({ default: () => <div data-shell="classic" /> }))
vi.mock('./components/next/NextShell', () => ({ default: () => <div data-shell="next" /> }))
vi.mock('./components/next/NxLogin', () => ({ default: () => <div data-shell="login-next" /> }))
vi.mock('./components/next/ViewerShell', () => ({ default: () => <div data-shell="viewer" /> }))

function session(
  opts: { viewer?: boolean; signedIn?: boolean; busy?: boolean; streaming?: Partial<DeviceStatus['streaming']> } = {},
) {
  const [isViewer] = createSignal(opts.viewer ?? false)
  const [showShortcuts, setShowShortcuts] = createSignal(false)
  const [showGallery, setShowGallery] = createSignal(false)
  const handleCapture = vi.fn()
  const handleStartWebStream = vi.fn()
  const handleStopWebStream = vi.fn()
  const handleStartRtspStream = vi.fn()
  const handleStopRtspStream = vi.fn()
  const handleStartRtmp = vi.fn()
  const handleStopRtmp = vi.fn()
  const setPlayerMode = vi.fn()
  const choosePlayerMode = vi.fn()
  // The web and RTSP streams live, RTMP armed but off — the state an
  // operator's console is usually in. A test's `streaming` overrides it.
  const [status, setStatus] = createSignal<DeviceStatus | null>({
    streaming: {
      isActive: true,
      webStreamingEnabled: true,
      webStreamingActive: true,
      rtspEnabled: true,
      rtspStreamingActive: true,
      rtmpEnabled: true,
      rtmpActive: false,
      ...opts.streaming,
    },
  } as DeviceStatus)
  const state = {
    isViewer,
    authChecked: () => true,
    authRequired: () => true,
    authenticated: () => opts.signedIn ?? true,
    status,
    streamActionLoading: () => opts.busy ?? false,
    handleCapture,
    handleStartWebStream,
    handleStopWebStream,
    handleStartRtspStream,
    handleStopRtspStream,
    handleStartRtmp,
    handleStopRtmp,
    playerMode: () => 'whep',
    setPlayerMode,
    choosePlayerMode,
    showGallery,
    setShowGallery,
    showShortcuts,
    setShowShortcuts,
  } as unknown as NextState
  /** The device's next status: what the keypress is waiting to hear. */
  const confirm = (streaming: Partial<DeviceStatus['streaming']>) =>
    setStatus((current) => (current ? { ...current, streaming: { ...current.streaming, ...streaming } } : current))
  return {
    state,
    confirm,
    handleCapture,
    handleStartWebStream,
    handleStopWebStream,
    handleStartRtspStream,
    handleStopRtspStream,
    handleStartRtmp,
    handleStopRtmp,
    setPlayerMode,
    choosePlayerMode,
    showShortcuts,
  }
}

function mount(state: NextState) {
  vi.mocked(useAppState).mockReturnValue(state as unknown as ReturnType<typeof useAppState>)
  render(() => <App />)
}

const shell = () => document.querySelector('[data-shell]')?.getAttribute('data-shell')
const html = document.documentElement

beforeEach(() => {
  localStorage.clear()
  // The mode store and the router are app-wide singletons: start every test
  // on the shipped console, on the picture.
  uiModeStore().set('next')
  hashRouter().navigate({ name: 'live' })
  streamStatsOverlayStore().set('auto')
  // So are the keymap, the full-screen bridge and the toggle answer — and
  // the keymap reads its storage once, when it is first asked for.
  resetShortcutStoreForTests()
  resetFullscreenBridgeForTests()
  resetStreamToggleNoticeForTests()
  resetGalleryOriginForTests()
  vi.mocked(downloadUrl).mockReset()
  const meta = document.createElement('meta')
  meta.name = 'theme-color'
  document.head.appendChild(meta)
})

afterEach(() => {
  cleanup()
  localStorage.clear()
  html.removeAttribute('data-ui')
  html.removeAttribute('data-theme')
  document.head.querySelector('meta[name="theme-color"]')?.remove()
})

describe('App — the shell dispatcher', () => {
  it('a viewer session gets the viewer shell — the role outranks a stored Classic UI choice', () => {
    uiModeStore().set('classic')
    mount(session({ viewer: true }).state)
    expect(shell()).toBe('viewer')
  })

  it('an operator keeps the stored mode, both ways', () => {
    uiModeStore().set('classic')
    mount(session().state)
    expect(shell()).toBe('classic')
    cleanup()
    uiModeStore().set('next')
    mount(session().state)
    expect(shell()).toBe('next')
  })

  it('the next skin follows the viewer shell, and the browser chrome with it', () => {
    // Left in this browser by an operator's visit: classic, in its light theme.
    uiModeStore().set('classic')
    localStorage.setItem('lenscast.theme', 'light')
    mount(session({ viewer: true }).state)
    expect(html.getAttribute('data-ui')).toBe('next')
    expect(html.getAttribute('data-theme')).toBeNull()
    expect(document.querySelector('meta[name="theme-color"]')?.getAttribute('content')).toBe('#07080c')
  })

  it("the operator's classic mode keeps its own skin and theme", () => {
    uiModeStore().set('classic')
    localStorage.setItem('lenscast.theme', 'light')
    mount(session().state)
    expect(html.getAttribute('data-ui')).toBe('classic')
    expect(html.getAttribute('data-theme')).toBe('light')
  })

  it('never rewrites the stored choice — the next operator to sign in here keeps it', () => {
    uiModeStore().set('classic')
    mount(session({ viewer: true }).state)
    expect(localStorage.getItem('lenscast.ui')).toBe('classic')
    expect(uiModeStore().mode()).toBe('classic')
  })

  it('the login screen still follows the stored mode before anyone has signed in', () => {
    uiModeStore().set('classic')
    mount(session({ signedIn: false }).state)
    expect(shell()).toBe('login-classic')
    cleanup()
    uiModeStore().set('next')
    mount(session({ signedIn: false }).state)
    expect(shell()).toBe('login-next')
  })
})

describe('App — the shortcuts in a viewer session', () => {
  it("Snap only downloads — the gallery save is an operator's write", () => {
    mount(session({ viewer: true }).state)
    handlers.snapshot?.()
    expect(downloadUrl).toHaveBeenLastCalledWith('/snapshot?highres=1')
    cleanup()
    mount(session().state)
    handlers.snapshot?.()
    expect(downloadUrl).toHaveBeenLastCalledWith('/snapshot?highres=1&save=1')
  })

  it('the capture and stream toggles sit out — the device would refuse the writes', () => {
    const viewer = session({ viewer: true })
    mount(viewer.state)
    handlers.capture?.()
    handlers['toggle-web']?.()
    handlers['toggle-rtsp']?.()
    handlers['toggle-rtmp']?.()
    handlers['toggle-ui']?.()
    const writes = [
      viewer.handleCapture,
      viewer.handleStartWebStream,
      viewer.handleStopWebStream,
      viewer.handleStartRtspStream,
      viewer.handleStopRtspStream,
      viewer.handleStartRtmp,
      viewer.handleStopRtmp,
    ]
    for (const action of writes) expect(action).not.toHaveBeenCalled()
    // The viewer shell is the role's screen: there is no console to switch to.
    expect(shell()).toBe('viewer')

    cleanup()
    // The control: an operator's keys reach the same actions.
    const operator = session()
    mount(operator.state)
    handlers.capture?.()
    handlers['toggle-web']?.()
    handlers['toggle-rtsp']?.()
    handlers['toggle-rtmp']?.()
    expect(operator.handleCapture).toHaveBeenCalledTimes(1)
    expect(operator.handleStopWebStream).toHaveBeenCalledTimes(1)
    expect(operator.handleStopRtspStream).toHaveBeenCalledTimes(1)
    expect(operator.handleStartRtmp).toHaveBeenCalledTimes(1)
  })

  it('gamma and volume reach the viewer too — view-only adjustments (issue #45)', () => {
    localStorage.removeItem('lenscast.previewAdjust')
    resetPreviewAdjustStoreForTests()
    const adjust = previewAdjustStore()
    mount(session({ viewer: true }).state)

    handlers['gamma-up']?.()
    handlers['gamma-up']?.()
    handlers['gamma-down']?.()
    expect(adjust.gamma()).toBe(1.05)
    handlers['gamma-reset']?.()
    expect(adjust.gamma()).toBe(1)

    handlers['volume-down']?.()
    expect(adjust.volume()).toBe(0.95)
    handlers['volume-mute']?.()
    expect(adjust.muted()).toBe(true)
    // A held mute key repeats: one hold, one toggle — never a flicker.
    handlers['volume-mute']?.(true)
    expect(adjust.muted()).toBe(true)
    handlers['volume-mute']?.(false)
    expect(adjust.volume()).toBe(0.95)

    // While the media viewer is open a higher overlay owns the keyboard:
    // the adjustments stand down rather than answering unseen.
    openMedia('some-clip', { type: 'VIDEO' })
    handlers['gamma-up']?.()
    handlers['volume-down']?.()
    expect(adjust.gamma()).toBe(1)
    expect(adjust.volume()).toBe(0.95)
    closeMedia()
    handlers['gamma-up']?.()
    expect(adjust.gamma()).toBe(1.05)
  })

  it('the gallery and search shortcuts reach the Media tab the viewer holds', () => {
    mount(session({ viewer: true }).state)
    handlers.gallery?.()
    expect(hashRouter().route()).toEqual({ name: 'media' })
    handlers.gallery?.()
    expect(hashRouter().route()).toEqual({ name: 'live' })
    handlers.search?.()
    expect(hashRouter().route()).toEqual({ name: 'media' })
  })

  it('the search key focuses the box once the gallery has rendered — and its wait ends with the app', () => {
    // The next skin keeps the box in its Media view (the stub shell here
    // renders none): a stand-in input carries its id.
    const input = document.createElement('input')
    input.id = 'gallery-search-input'
    document.body.appendChild(input)
    try {
      vi.useFakeTimers()
      mount(session({ viewer: true }).state)
      // The key opens the Media view: the focus waits for the render…
      handlers.search?.()
      expect(document.activeElement).not.toBe(input)
      vi.advanceTimersByTime(50)
      expect(document.activeElement).toBe(input)

      // …and a wait still pending at teardown is dropped with the app: it
      // must never run against a document that is gone.
      hashRouter().navigate({ name: 'live' })
      handlers.search?.()
      cleanup()
      const byId = vi.spyOn(document, 'getElementById')
      vi.runAllTimers()
      expect(byId).not.toHaveBeenCalled()
      byId.mockRestore()
    } finally {
      vi.useRealTimers()
      input.remove()
    }
  })

  it('the gallery key opens without landing in the search box — and closes again on the second press', () => {
    const input = document.createElement('input')
    input.id = 'gallery-search-input'
    document.body.appendChild(input)
    try {
      vi.useFakeTimers()
      mount(session({ viewer: true }).state)
      // G browses; '/' searches (issue #41). Opening must leave focus alone:
      // were the box focused, the second G would be typed into it instead of
      // closing the gallery.
      handlers.gallery?.()
      expect(hashRouter().route()).toEqual({ name: 'media' })
      vi.advanceTimersByTime(50)
      expect(document.activeElement).not.toBe(input)
      handlers.gallery?.()
      expect(hashRouter().route()).toEqual({ name: 'live' })
    } finally {
      vi.useRealTimers()
      input.remove()
    }
  })

  it('the classic gallery key opens without focusing the box too — the second press closes the overlay', () => {
    uiModeStore().set('classic')
    const input = document.createElement('input')
    input.id = 'gallery-search-input'
    document.body.appendChild(input)
    try {
      vi.useFakeTimers()
      const s = session()
      mount(s.state)
      handlers.gallery?.()
      expect(s.state.showGallery()).toBe(true)
      vi.advanceTimersByTime(50)
      expect(document.activeElement).not.toBe(input)
      handlers.gallery?.()
      expect(s.state.showGallery()).toBe(false)
    } finally {
      vi.useRealTimers()
      input.remove()
    }
  })

  it('the closing G hands back the screen the gallery was opened from', () => {
    mount(session({ viewer: true }).state)
    hashRouter().navigate({ name: 'logs', tab: 'audit' })
    handlers.gallery?.()
    expect(hashRouter().route()).toEqual({ name: 'media' })
    handlers.gallery?.()
    expect(hashRouter().route()).toEqual({ name: 'logs', tab: 'audit' })
  })

  it('the search key remembers its origin as well, and a deep-linked Media view closes to Live', () => {
    mount(session({ viewer: true }).state)
    hashRouter().navigate({ name: 'detection' })
    handlers.search?.()
    expect(hashRouter().route()).toEqual({ name: 'media' })
    handlers.gallery?.()
    expect(hashRouter().route()).toEqual({ name: 'detection' })

    // No origin was recorded for a direct #/media arrival.
    resetGalleryOriginForTests()
    hashRouter().navigate({ name: 'media' })
    handlers.gallery?.()
    expect(hashRouter().route()).toEqual({ name: 'live' })
  })

  it('the shortcuts overlay never opens — and never waits for the next operator', () => {
    const viewer = session({ viewer: true })
    mount(viewer.state)
    handlers.help?.()
    expect(viewer.showShortcuts()).toBe(false)

    cleanup()
    const operator = session()
    mount(operator.state)
    handlers.help?.()
    expect(operator.showShortcuts()).toBe(true)
  })

  it("the viewer's own keys still work: the player ladder and the stats overlay", () => {
    const viewer = session({ viewer: true })
    mount(viewer.state)
    handlers['cycle-player']?.()
    // One step down the ladder, as a choice the next visit remembers.
    expect(viewer.choosePlayerMode.mock.calls).toEqual([['h264']])
    expect(viewer.setPlayerMode).not.toHaveBeenCalled()
    handlers.stats?.()
    // auto → on: the button's own cycle.
    expect(streamStatsOverlayStore().mode()).toBe('on')
  })
})

describe('App — the keys issue #41 asks for', () => {
  const answer = () => document.querySelector('.app .stream-toggle-notice') as HTMLElement
  /** Let the signal changes run their effects and the DOM catch up. */
  const settle = () => new Promise<void>((resolve) => setTimeout(resolve, 0))

  it('M is the RTMP lane: start when it is armed and off, stop when it is live', () => {
    const off = session({ streaming: { rtmpEnabled: true, rtmpActive: false } })
    mount(off.state)
    handlers['toggle-rtmp']?.()
    expect(off.handleStartRtmp).toHaveBeenCalledTimes(1)
    expect(off.handleStopRtmp).not.toHaveBeenCalled()

    cleanup()
    const on = session({ streaming: { rtmpEnabled: true, rtmpActive: true } })
    mount(on.state)
    handlers['toggle-rtmp']?.()
    expect(on.handleStopRtmp).toHaveBeenCalledTimes(1)
    expect(on.handleStartRtmp).not.toHaveBeenCalled()
  })

  it('W and R keep their lanes', () => {
    // The web stream live, RTSP armed and off.
    const operator = session({ streaming: { rtspEnabled: true, rtspStreamingActive: false } })
    mount(operator.state)
    handlers['toggle-web']?.()
    handlers['toggle-rtsp']?.()
    expect(operator.handleStopWebStream).toHaveBeenCalledTimes(1)
    expect(operator.handleStartWebStream).not.toHaveBeenCalled()
    expect(operator.handleStartRtspStream).toHaveBeenCalledTimes(1)
    expect(operator.handleStopRtspStream).not.toHaveBeenCalled()
  })

  it('a lane that is neither live nor armed ignores its key — and so does a busy device', () => {
    const disarmed = session({ streaming: { rtmpEnabled: false, rtmpActive: false } })
    mount(disarmed.state)
    handlers['toggle-rtmp']?.()
    expect(disarmed.handleStartRtmp).not.toHaveBeenCalled()

    cleanup()
    const busy = session({ busy: true })
    mount(busy.state)
    handlers['toggle-web']?.()
    handlers['toggle-rtmp']?.()
    expect(busy.handleStopWebStream).not.toHaveBeenCalled()
    expect(busy.handleStartRtmp).not.toHaveBeenCalled()
  })

  it('the toggle is answered once the device confirms it — ON after a start, OFF after a stop', async () => {
    const operator = session()
    mount(operator.state)
    expect(answer().hidden).toBe(true)

    handlers['toggle-rtmp']?.()
    // The key has been pressed; the device has not answered yet — a poll
    // that only repeats the state it was in says nothing.
    operator.confirm({ clientCount: 2 })
    await settle()
    expect(answer().hidden).toBe(true)

    operator.confirm({ rtmpActive: true })
    await vi.waitFor(() => expect(answer().textContent).toBe('RTMP stream: ON'))
    expect(answer().hidden).toBe(false)

    // And back off.
    handlers['toggle-rtmp']?.()
    operator.confirm({ rtmpActive: false })
    await vi.waitFor(() => expect(answer().textContent).toBe('RTMP stream: OFF'))
  })

  it('a toggle the device never confirms is not answered — the wait forgets itself', async () => {
    vi.useFakeTimers()
    try {
      const operator = session()
      mount(operator.state)
      handlers['toggle-rtmp']?.()
      await vi.advanceTimersByTimeAsync(TOGGLE_WAIT_MS + 1)
      // The lane changes long after the keypress: a change of its own, and
      // not the answer to a key nobody is waiting on any more.
      operator.confirm({ rtmpActive: true })
      await vi.advanceTimersByTimeAsync(0)
      expect(answer().hidden).toBe(true)
    } finally {
      vi.useRealTimers()
    }
  })

  it('in full screen the edge says nothing — the preview container says it there', async () => {
    const operator = session()
    mount(operator.state)
    handlers['toggle-rtmp']?.()
    operator.confirm({ rtmpActive: true })
    await vi.waitFor(() => expect(answer().hidden).toBe(false))
    setPreviewFullscreenActive(true)
    await vi.waitFor(() => expect(answer().hidden).toBe(true))
  })

  it('U switches the console, both ways', async () => {
    mount(session().state)
    expect(shell()).toBe('next')
    handlers['toggle-ui']?.()
    await vi.waitFor(() => expect(shell()).toBe('classic'))
    handlers['toggle-ui']?.()
    await vi.waitFor(() => expect(shell()).toBe('next'))
  })

  it('in a viewer session U leaves the stored choice alone', () => {
    uiModeStore().set('classic')
    mount(session({ viewer: true }).state)
    handlers['toggle-ui']?.()
    expect(uiModeStore().mode()).toBe('classic')
  })

  it('F asks the mounted preview through the bridge — a viewer may ask too', () => {
    mount(session().state)
    expect(fullscreenRequests()).toBe(0)
    handlers['toggle-fullscreen']?.()
    handlers['toggle-fullscreen']?.()
    expect(fullscreenRequests()).toBe(2)

    cleanup()
    mount(session({ viewer: true }).state)
    handlers['toggle-fullscreen']?.()
    expect(fullscreenRequests()).toBe(3)
  })

  it('the listener is given the keymap in force — a rebind lands on the next key, no reload', () => {
    mount(session().state)
    expect(hookOptions.keymap?.()).toEqual(DEFAULT_KEYMAP)
    const shortcuts = shortcutStore()

    // While a row waits for its key, the listener stands down.
    shortcuts.startListening('capture')
    expect(hookOptions.suspended?.()).toBe(true)
    shortcuts.commit('g')
    expect(hookOptions.suspended?.()).toBe(false)
    // A trade: the gallery takes the key Capture gave up.
    expect(hookOptions.keymap?.().capture).toBe('g')
    expect(hookOptions.keymap?.().gallery).toBe('c')

    shortcuts.unbind('toggle-rtmp')
    expect(hookOptions.keymap?.()['toggle-rtmp']).toBeNull()

    shortcuts.reset()
    expect(hookOptions.keymap?.()).toEqual(DEFAULT_KEYMAP)
  })

  it('suspends global shortcuts while a media viewer or modal overlay is open (issue #41)', () => {
    const s = session()
    mount(s.state)
    expect(hookOptions.suspended?.()).toBe(false)

    // Shared media viewer (next UI Media view / deep links / event feed).
    openMedia('photo-1', { type: 'PHOTO' })
    expect(hookOptions.suspended?.()).toBe(true)
    closeMedia()
    expect(hookOptions.suspended?.()).toBe(false)

    // Directly mounted MediaViewer (classic Gallery local viewer).
    const releaseMount = trackMediaViewerMount()
    expect(hookOptions.suspended?.()).toBe(true)
    releaseMount()
    expect(hookOptions.suspended?.()).toBe(false)

    // Shortcuts modal.
    s.state.setShowShortcuts(true)
    expect(hookOptions.suspended?.()).toBe(true)
    s.state.setShowShortcuts(false)
    expect(hookOptions.suspended?.()).toBe(false)

    // Modal scrims suspend global keys, while the classic gallery grid itself does not.
    const galleryGrid = document.createElement('div')
    galleryGrid.className = 'gallery-overlay'
    document.body.appendChild(galleryGrid)
    try {
      expect(hookOptions.suspended?.()).toBe(false)
    } finally {
      galleryGrid.remove()
    }

    const scrim = document.createElement('div')
    scrim.className = 'nx-modal-scrim'
    document.body.appendChild(scrim)
    try {
      expect(hookOptions.suspended?.()).toBe(true)
    } finally {
      scrim.remove()
    }
    expect(hookOptions.suspended?.()).toBe(false)
  })
})
