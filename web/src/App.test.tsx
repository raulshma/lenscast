// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { ShortcutHandlers } from './hooks/useKeyboardShortcuts'
import { useAppState } from './hooks/useAppState'
import { downloadUrl } from './lib/download'
import { hashRouter } from './lib/router'
import { streamStatsOverlayStore } from './lib/streamStatsOverlay'
import { uiModeStore } from './lib/uiMode'
import type { NextState } from './components/next/NextState'
import App from './App'

// The shell dispatcher (issue #40): which screen a session gets. The state
// and every shell are stubbed to markers — App owns nothing else — so what
// is under test is the policy: the role outranks the stored UI mode, the next
// skin follows the viewer shell while the stored choice stands untouched,
// and the write shortcuts sit a viewer session out.

let handlers: ShortcutHandlers = {}
vi.mock('./hooks/useKeyboardShortcuts', () => ({
  useKeyboardShortcuts: (next: ShortcutHandlers) => {
    handlers = next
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

function session(opts: { viewer?: boolean; signedIn?: boolean } = {}) {
  const [isViewer] = createSignal(opts.viewer ?? false)
  const [showShortcuts, setShowShortcuts] = createSignal(false)
  const [showGallery, setShowGallery] = createSignal(false)
  const handleCapture = vi.fn()
  const handleStartWebStream = vi.fn()
  const handleStopWebStream = vi.fn()
  const handleStartRtspStream = vi.fn()
  const handleStopRtspStream = vi.fn()
  const setPlayerMode = vi.fn()
  const state = {
    isViewer,
    authChecked: () => true,
    authRequired: () => true,
    authenticated: () => opts.signedIn ?? true,
    status: () => ({
      streaming: {
        isActive: true,
        webStreamingEnabled: true,
        webStreamingActive: true,
        rtspEnabled: true,
        rtspStreamingActive: true,
      },
    }),
    streamActionLoading: () => false,
    handleCapture,
    handleStartWebStream,
    handleStopWebStream,
    handleStartRtspStream,
    handleStopRtspStream,
    playerMode: () => 'whep',
    setPlayerMode,
    showGallery,
    setShowGallery,
    showShortcuts,
    setShowShortcuts,
  } as unknown as NextState
  return { state, handleCapture, handleStartWebStream, handleStopWebStream, handleStartRtspStream, handleStopRtspStream, setPlayerMode, showShortcuts }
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
    for (const action of [viewer.handleCapture, viewer.handleStartWebStream, viewer.handleStopWebStream, viewer.handleStartRtspStream, viewer.handleStopRtspStream]) {
      expect(action).not.toHaveBeenCalled()
    }

    cleanup()
    // The control: an operator's keys reach the same actions.
    const operator = session()
    mount(operator.state)
    handlers.capture?.()
    handlers['toggle-web']?.()
    handlers['toggle-rtsp']?.()
    expect(operator.handleCapture).toHaveBeenCalledTimes(1)
    expect(operator.handleStopWebStream).toHaveBeenCalledTimes(1)
    expect(operator.handleStopRtspStream).toHaveBeenCalledTimes(1)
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
    expect(viewer.setPlayerMode).toHaveBeenCalledTimes(1)
    expect(viewer.setPlayerMode.mock.calls[0][0]).not.toBe('whep')
    handlers.stats?.()
    // auto → on: the button's own cycle.
    expect(streamStatsOverlayStore().mode()).toBe('on')
  })
})
