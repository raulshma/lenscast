import { ErrorBoundary, Match, Show, Switch, createEffect, createMemo, createSignal, onCleanup } from 'solid-js'
import { useAppState } from './hooks/useAppState'
import { useTheme } from './hooks/useTheme'
import { useNextTheme } from './hooks/useNextTheme'
import { useKeyboardShortcuts } from './hooks/useKeyboardShortcuts'
import LoginScreen from './components/LoginScreen'
import LegacyShell from './components/legacy/LegacyShell'
import NextShell from './components/next/NextShell'
import NxLogin from './components/next/NxLogin'
import ViewerShell from './components/next/ViewerShell'
import StreamToggleNotice from './components/StreamToggleNotice'
import { cyclePlayerMode } from './video/playerLadder'
import { otherUiMode, shellFor, uiModeStore } from './lib/uiMode'
import { streamStatsOverlayStore } from './lib/streamStatsOverlay'
import { shortcutStore } from './lib/shortcutStore'
import { previewFullscreenActive, requestFullscreenToggle } from './lib/fullscreenBridge'
import { previewAdjustStore } from './lib/previewAdjustStore'
import { higherOverlayOpen, mediaViewerOpen } from './lib/viewerStore'
import { TOGGLE_WAIT_MS, announceStreamToggle, toggleConfirmed, toggleVerdict, type ToggleLane } from './lib/streamToggleNotice'
import { hashRouter } from './lib/router'
import { closeGalleryRoute, rememberGalleryOrigin } from './lib/galleryReturn'
import { focusGallerySearch } from './lib/galleryFocus'
import { downloadUrl, snapshotUrl } from './lib/download'
import { t } from './lib/i18n'
import './App.css'

/**
 * App is the shell dispatcher: it owns the single useAppState instance, the
 * global keyboard shortcuts, the auth gate, and the persisted classic/next
 * UI-mode switch. Everything below the auth gate is one of the shells —
 * ViewerShell (a read-only session's screen: the role outranks the stored
 * mode), NextShell (the console, shipped default) or LegacyShell (the
 * classic UI, still switchable). Only one mounts at a time; the shared
 * state instance means the switch is instant and nothing re-polls.
 */

/**
 * How long the search key's focus waits for the gallery to render. Solid
 * renders the view synchronously with the route or signal flip; one
 * macrotask later the input exists.
 */
const SEARCH_FOCUS_WAIT_MS = 50

function App() {
  const state = useAppState()
  const ui = uiModeStore()
  // The shell for this session. A viewer never reaches an operator console
  // (issue #40): lib/uiMode's shellFor lets the role outrank the stored mode.
  const shell = createMemo(() => shellFor({ isViewer: state.isViewer(), uiMode: ui.mode() }))
  // Each shell's theme semantics apply only while that UI mode is active:
  // both shells use dark = attribute absent, light adds data-theme="light"
  // (they differ only in storage keys: lenscast.theme vs
  // lenscast.nextTheme). Both guards are read reactively, so switching
  // modes re-applies the right attribute — including on the login screen,
  // which the dispatcher renders itself. The viewer shell is a next-UI
  // surface: it has no classic skin, however the mode is stored.
  const { theme, toggleTheme } = useTheme(() => shell() === 'classic')
  const { theme: nextTheme, toggleTheme: toggleNextTheme } = useNextTheme()

  // Mirror the mode + next theme onto <html> for CSS scoping and so a shell
  // switch after mount stays consistent with the pre-paint boot snippet in
  // index.html. The browser chrome follows the active surface (next's
  // charcoal canvas).
  createEffect(() => {
    const root = document.documentElement
    const mode = shell() === 'viewer' ? 'next' : ui.mode()
    root.setAttribute('data-ui', mode)
    const meta = document.querySelector('meta[name="theme-color"]')
    if (mode === 'next') {
      if (nextTheme() === 'light') root.setAttribute('data-theme', 'light')
      else root.removeAttribute('data-theme')
      if (meta) meta.setAttribute('content', nextTheme() === 'dark' ? '#07080c' : '#eef1f5')
    } else {
      // Classic's light surface is #f2f3f9 (App.css); keep the browser
      // chrome in step when switching back from the console.
      if (meta) meta.setAttribute('content', theme() === 'light' ? '#f2f3f9' : '#07080c')
    }
  })

  // ── Stream toggles by key, and their answer on screen (issue #41) ──
  // A key has no button to change under the hand, so each toggle is
  // confirmed out loud: the keypress remembers the lane's confirmed state,
  // and the first status that differs from it is the answer ("Web stream:
  // ON"). The rules — what a key asks for on a given status, and what
  // counts as confirmation — are lib/streamToggleNotice's; a toggle the
  // device refuses shows its error as ever and never earns a notice, and the
  // wait forgets itself, so a stale one cannot answer for a later change.
  const [toggleWait, setToggleWait] = createSignal<{ lane: ToggleLane; before: boolean } | null>(null)
  let toggleWaitTimer: ReturnType<typeof setTimeout> | null = null
  onCleanup(() => {
    if (toggleWaitTimer) clearTimeout(toggleWaitTimer)
  })
  createEffect(() => {
    const wait = toggleWait()
    if (wait && toggleConfirmed(wait, state.status()?.streaming)) {
      announceStreamToggle(wait.lane, !wait.before)
      setToggleWait(null)
    }
  })
  function toggleStream(lane: ToggleLane) {
    if (state.isViewer() || state.streamActionLoading()) return
    const verdict = toggleVerdict(lane, state.status()?.streaming)
    if (verdict === 'none') return
    setToggleWait({ lane, before: verdict === 'stop' })
    if (toggleWaitTimer) clearTimeout(toggleWaitTimer)
    toggleWaitTimer = setTimeout(() => setToggleWait(null), TOGGLE_WAIT_MS)
    if (lane === 'web') {
      if (verdict === 'stop') state.handleStopWebStream()
      else state.handleStartWebStream()
    } else if (lane === 'rtsp') {
      if (verdict === 'stop') state.handleStopRtspStream()
      else state.handleStartRtspStream()
    } else if (verdict === 'stop') {
      state.handleStopRtmp()
    } else {
      state.handleStartRtmp()
    }
  }

  // One global keydown listener; every guard (editable focus, modifier keys,
  // the key map) is the pure lib/shortcuts module. The map is the operator's
  // own (lib/shortcutStore — remappable in the shortcuts overlay, issue #41),
  // and the listener stands down while that overlay is waiting for a key or a
  // modal / media viewer owns the keyboard above the dashboard.
  // Write shortcuts skip viewer sessions — the same POSTs the buttons fire
  // would 403 — and the gating mirrors the buttons exactly (stream enabled
  // flags, action busy, active stream for capture).
  const shortcuts = shortcutStore()
  // The search key can ask for the gallery's search box while opening the
  // gallery: the focus then waits one macrotask for the render. The waits are
  // the app's own — they end with it, so none outlives the document it aims at.
  const searchFocusWaits = new Set<ReturnType<typeof setTimeout>>()
  onCleanup(() => searchFocusWaits.forEach((wait) => clearTimeout(wait)))
  const focusSearchOnceRendered = () => {
    const wait = setTimeout(() => {
      searchFocusWaits.delete(wait)
      focusGallerySearch()
    }, SEARCH_FOCUS_WAIT_MS)
    searchFocusWaits.add(wait)
  }
  useKeyboardShortcuts({
    capture: () => {
      if (state.isViewer()) return
      if (state.status()?.streaming?.isActive) state.handleCapture()
    },
    snapshot: () => {
      // The gallery save is an operator's write: a viewer only downloads.
      downloadUrl(snapshotUrl(!state.isViewer()))
    },
    'toggle-web': () => toggleStream('web'),
    'toggle-rtsp': () => toggleStream('rtsp'),
    'toggle-rtmp': () => toggleStream('rtmp'),
    'cycle-player': () => {
      // The operator choosing a rung: remembered for the next visit.
      state.choosePlayerMode(cyclePlayerMode(state.playerMode()))
    },
    // Full screen is a viewer's key too: it asks through the bridge, and the
    // mounted preview answers. None mounted: nothing happens.
    'toggle-fullscreen': () => requestFullscreenToggle(),
    stats: () => {
      streamStatsOverlayStore().cycle()
    },
    // Preview adjustment (issue #45): view-only writes to this browser's own
    // picture/gain, so they stand for viewer sessions too — unlike the write
    // shortcuts above. They stand down while the media viewer is open (a
    // higher overlay owns the keyboard; adjusting the hidden preview behind
    // a recorded clip would answer keys the viewer cannot see). A held
    // gamma/volume key repeats into a ramp; the mute toggle ignores repeats
    // or one hold would flicker the lane silent/loud.
    'gamma-down': () => {
      if (mediaViewerOpen()) return
      previewAdjustStore().adjustGamma(-1)
    },
    'gamma-up': () => {
      if (mediaViewerOpen()) return
      previewAdjustStore().adjustGamma(1)
    },
    'gamma-reset': () => {
      if (mediaViewerOpen()) return
      previewAdjustStore().resetGamma()
    },
    'volume-down': () => {
      if (mediaViewerOpen()) return
      previewAdjustStore().adjustVolume(-1)
    },
    'volume-up': () => {
      if (mediaViewerOpen()) return
      previewAdjustStore().adjustVolume(1)
    },
    'volume-mute': (repeat) => {
      if (repeat || mediaViewerOpen()) return
      previewAdjustStore().toggleMute()
    },
    gallery: () => {
      // Classic keeps the gallery as an overlay: one press opens, the next
      // uncovers whatever was underneath. The next UI's gallery is the Media
      // route, so the screen it was opened from is remembered and handed back
      // by the closing press. Neither lands in the search box: G browses,
      // '/' searches (issue #41) — focusing here would turn the second G into
      // a typed character and leave the gallery open.
      if (shell() !== 'classic') {
        const current = hashRouter().route()
        if (current.name === 'media') {
          closeGalleryRoute()
        } else {
          rememberGalleryOrigin(current)
          hashRouter().navigate({ name: 'media' })
        }
        return
      }
      state.setShowGallery(!state.showGallery())
    },
    search: () => {
      if (shell() !== 'classic') {
        const current = hashRouter().route()
        if (current.name === 'media') focusGallerySearch()
        else {
          rememberGalleryOrigin(current)
          hashRouter().navigate({ name: 'media' })
          focusSearchOnceRendered()
        }
        return
      }
      if (state.showGallery()) focusGallerySearch()
      else {
        state.setShowGallery(true)
        focusSearchOnceRendered()
      }
    },
    help: () => {
      // The shortcuts overlay belongs to the operator consoles. A viewer has
      // no shell to show it — and the flag must not wait behind the shell
      // for the next operator who signs in here.
      if (state.isViewer()) return
      state.setShowShortcuts(!state.showShortcuts())
    },
    'toggle-ui': () => {
      // The viewer shell is the role's screen, not one of the two consoles:
      // it has no other side to switch to.
      if (state.isViewer()) return
      ui.set(otherUiMode(ui.mode()))
    },
  }, {
    enabled: () => state.authChecked() && (!state.authRequired() || state.authenticated()),
    suspended: () => shortcuts.listening() !== null || state.showShortcuts() || higherOverlayOpen(),
    keymap: shortcuts.keymap,
  })

  return (
    <div class="app">
      <Show when={!state.authChecked()} fallback={
        <Show when={state.authRequired() && !state.authenticated()} fallback={
          <ErrorBoundary fallback={(err) => (
            <div class="app-loading" style={{ padding: '24px' }}>
              <div class="error-banner" style={{ 'max-width': '720px', width: '100%' }}>
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <circle cx="12" cy="12" r="10" />
                  <line x1="12" y1="8" x2="12" y2="12" />
                  <line x1="12" y1="16" x2="12.01" y2="16" />
                </svg>
                <span>{t('app.renderError', { error: String(err) })}</span>
              </div>
            </div>
          )}>
            {/* The dispatch: shellFor's verdict picks the shell, and only one
                mounts at a time. */}
            <Switch fallback={<NextShell state={state} theme={nextTheme} toggleTheme={toggleNextTheme} />}>
              <Match when={shell() === 'classic'}>
                <LegacyShell state={state} theme={theme} toggleTheme={toggleTheme} />
              </Match>
              <Match when={shell() === 'viewer'}>
                <ViewerShell state={state} />
              </Match>
            </Switch>
          </ErrorBoundary>
        }>
          <Show when={ui.mode() === 'classic'} fallback={
            <NxLogin
              loginUser={state.loginUser}
              setLoginUser={state.setLoginUser}
              loginPass={state.loginPass}
              setLoginPass={state.setLoginPass}
              loginError={state.loginError}
              loginLoading={state.loginLoading}
              handleLogin={state.handleLogin}
            />
          }>
            <LoginScreen
              loginUser={state.loginUser}
              setLoginUser={state.setLoginUser}
              loginPass={state.loginPass}
              setLoginPass={state.setLoginPass}
              loginError={state.loginError}
              loginLoading={state.loginLoading}
              handleLogin={state.handleLogin}
            />
          </Show>
        </Show>
      }>
        <div class="app-loading">
          <div class="login-lens-ring">
            <div class="login-lens-inner">
              <img src="/logo.svg" alt="LensCast" width="36" height="36" />
            </div>
          </div>
        </div>
      </Show>
      {/* A stream toggle made by key is answered here on every view (issue
          #41) — except in full screen, where the preview draws the answer
          inside its container, the only thing on screen. */}
      <StreamToggleNotice hidden={previewFullscreenActive()} />
    </div>
  )
}

export default App
