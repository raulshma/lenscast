import { For, Show, createEffect, createMemo, createSignal, onCleanup, onMount, type Accessor } from 'solid-js'
import { getDetectionEvents } from '../../api/client'
import type { NextState } from './NextState'
import type { NextThemeMode } from '../../hooks/useNextTheme'
import { uiModeStore } from '../../lib/uiMode'
import { cachedByKey } from '../../lib/cachedByKey'
import { useInspectorLayout } from '../../hooks/useInspectorLayout'
import { pickStreamStatsChips, streamStatsOverlayStore } from '../../lib/streamStatsOverlay'
import { h264TuningStore } from '../../lib/h264TuningStore'
import { h264HeaderBadge } from '../../video/h264Tuning'
import { hashRouter, isNextRoute, toNextRoute, type RouteName } from '../../lib/router'
import { rememberGalleryOrigin } from '../../lib/galleryReturn'
import { LOCALES, LOCALE_DISPLAY_NAMES, locale, setLocale, t, type Locale } from '../../lib/i18n'
import {
  IconLive,
  IconMedia,
  IconShield,
  IconLogs,
  IconSliders,
  IconSun,
  IconMoon,
  IconKeyboard,
  IconLogout,
  IconUndo,
  IconGlobe,
  IconRecord,
  IconWarning,
  IconLock,
  IconBattery,
  IconTherm,
  IconSignal,
  IconChevronLeft,
  IconChevronRight,
} from '../icons'
import { Led, Badge, Toaster, pushToast, toastFailures } from './ui'
import {
  channelStates,
  channelLed,
  formatKbps,
  formatFps,
  linkLed,
  linkLabel,
  batteryTone,
  thermalTone,
  thermalLabel,
  vitalToneClass,
  type ChannelState,
} from './lib/telemetry'
import LiveView from './views/LiveView'
import MediaView from './views/MediaView'
import DetectionView from './views/DetectionView'
import LogsView from './views/LogsView'
import SystemView from './views/SystemView'
import ShortcutsOverlay from '../ShortcutsOverlay'
import { MediaViewerOverlay } from '../MediaViewer'
import StreamPipHost from './StreamPipHost'

interface Props {
  state: NextState
  theme: () => NextThemeMode
  toggleTheme: () => void
}

const SIDEBAR_KEY = 'lenscast.nextSidebar'

function readStoredCompact(): boolean {
  try {
    return localStorage.getItem(SIDEBAR_KEY) === 'compact'
  } catch {
    return false
  }
}

/**
 * The operator console shell: a rail-first sidebar (brand mark, view
 * items, REC row, vitals dock, utility row), a 36px telemetry
 * statusline (LIVE, channel LEDs, throughput, clients, REC, thermal,
 * battery, saving), and the view outlet. All state is the dispatcher's
 * shared useAppState instance; the theme signal comes from the
 * dispatcher too (it owns the DOM attribute). Below 1024px the sidebar
 * auto-compacts; below 768px it docks as a labelled bottom tab bar
 * (layout.css).
 */
export default function NextShell(props: Props) {
  const state = props.state
  const inspectorLayout = useInspectorLayout(state)
  const ui = uiModeStore()
  const router = hashRouter()
  const theme = props.theme
  const toggleTheme = props.toggleTheme

  // Sidebar width preference — a desktop affordance; the breakpoints
  // below 1024px compact regardless of it (CSS decides).
  const [compact, setCompact] = createSignal(readStoredCompact())
  const toggleCompact = () => {
    const next = !compact()
    setCompact(next)
    try {
      localStorage.setItem(SIDEBAR_KEY, next ? 'compact' : 'wide')
    } catch {
      /* private mode: the toggle just won't persist */
    }
  }

  // Legacy hashes redirect into the next UI's own route space, one hop
  // after they arrive (bookmarks, notification deep links).
  createEffect(() => {
    const route = router.route()
    if (!isNextRoute(route.name)) router.navigate(toNextRoute(route))
  })

  const view = (): RouteName => {
    const name = router.route().name
    return isNextRoute(name) ? name : 'live'
  }

  // The Media view is keep-alive after its first visit: mounted hidden
  // rather than unmounted, so its pager, scroll, and selection survive a
  // trip to Live and back (its own listeners gate on the route). Mounting
  // stays lazy — a console that never opens Media never pays its fetch.
  const [mediaSeen, setMediaSeen] = createSignal(view() === 'media')
  createEffect(() => {
    if (view() === 'media') setMediaSeen(true)
  })

  const viewLabel = (name: RouteName): string => {
    switch (name) {
      case 'live':
        return t('view.live')
      case 'media':
        return t('view.media')
      case 'detection':
        return t('view.detection')
      case 'logs':
        return t('view.logs')
      case 'system':
        return t('view.system')
      default:
        return t('view.live')
    }
  }

  const VIEW_ICONS: Record<string, typeof IconLive> = {
    live: IconLive,
    media: IconMedia,
    detection: IconShield,
    logs: IconLogs,
    system: IconSliders,
  }

  // Action failures and capture confirmations surface as toasts — the
  // console never fails silently (classic shows these in a banner). The
  // viewer shell answers the same reports the same way (toastFailures).
  toastFailures(state.errorReport)

  // The logs nav badge: the retained unread detection count, polled on
  // the same quiet cadence as the stats cards. An old device without the
  // count simply never badges. Leaving the Logs view re-reads it right
  // away, since triage happens there.
  const [unreadCount, setUnreadCount] = createSignal(0)
  const refreshUnread = async () => {
    try {
      const result = await getDetectionEvents(1)
      if (result.unread != null) setUnreadCount(result.unread)
    } catch {
      // Keep the last known count; the next poll retries.
    }
  }
  onMount(() => {
    void refreshUnread()
    const timer = setInterval(() => {
      if (typeof document !== 'undefined' && document.hidden) return
      void refreshUnread()
    }, 30_000)
    onCleanup(() => clearInterval(timer))
  })
  let lastView: string | undefined
  createEffect(() => {
    const current = view()
    if (lastView === 'logs' && current !== 'logs') void refreshUnread()
    lastView = current
  })

  createEffect(() => {
    const msg = state.captureMsg()
    if (msg) pushToast(msg.endsWith('…') ? 'info' : 'success', msg)
  })

  const streaming = () => state.status()?.streaming
  const isLive = () => streaming()?.isActive === true

  const channels = createMemo(() => channelStates(state.status()))
  const channelCodes = createMemo(() => channels().map((c) => c.code))

  // TX/FPS read the PREVIEW's own lane via the picker (issue #25): the
  // measured bitrate/fps of the rung the preview is showing — the MJPEG
  // clients' on MJPEG, libwebrtc's on WHEP, the encoded lane's on H264/HLS
  // — never another lane's numbers and never the adaptation ladders'
  // congestion estimate. state.playerMode is the one preview-mode signal
  // (StreamPreview consumes the same one, as props). The lib's chip verdict
  // is the single source of truth (toggle mode + auto's legacy adaptive
  // gate + honest zero): a null value from it hides the chip, no second
  // gate.
  const statsOverlay = streamStatsOverlayStore()
  const chips = () => pickStreamStatsChips(statsOverlay.mode(), state.status(), state.playerMode(), isLive())
  const txLabel = (): string | null => {
    const kbps = chips().bitrateKbps
    return kbps ? formatKbps(kbps) : null
  }
  const fpsLabel = (): string | null => {
    const fps = chips().fps
    return fps ? formatFps(fps) : null
  }

  const clientsLabel = (): number | null => {
    const s = streaming()
    if (!s) return null
    return (s.clientCount ?? 0) + (s.whepClients ?? 0)
  }

  // The H.264 tuning badge (issue #46): the strip's answer to "which
  // H.264 preview profile is in force" — visible for the whole live
  // preview (and while a benchmark measures it), so the tuning state
  // reads from the header, not only from the preview action bar.
  const h264Tuning = h264TuningStore()
  const h264BadgeText = (): string | null => {
    const badge = h264HeaderBadge({
      preset: h264Tuning.preset(),
      autoProfile: h264Tuning.autoProfile(),
      benchmarking: h264Tuning.benchmarking(),
      livePreview: view() === 'live',
    })
    if (!badge) return null
    if (badge.kind === 'benchmarking') return t('preview.h264BadgeRunning')
    const name =
      badge.profile === 'low'
        ? t('preview.h264LowLatency')
        : badge.profile === 'steady'
          ? t('preview.h264Steady')
          : t('preview.h264Balanced')
    const profile = badge.viaAuto && badge.profile === 'balanced' ? t('preview.h264Auto') : badge.viaAuto ? `${t('preview.h264Auto')} · ${name}` : name
    return t('preview.h264Badge', { profile })
  }

  const battery = () => state.status()?.battery
  const batteryToneClass = (): string => vitalToneClass(batteryTone(battery()?.level))
  const thermalToneClass = (): string => vitalToneClass(thermalTone(state.status()?.thermal))
  const quality = () => state.status()?.connectionQuality?.qualityLevel
  const linkToneClass = (): string => vitalToneClass(linkLed(quality()))

  return (
    <div class="nx-shell" classList={{ 'nx-shell-compact': compact() }}>
      <nav class="nx-sidebar" aria-label={t('nav.newUi')}>
        <div class="nx-side-head">
          <img src="/logo.svg" alt="LensCast" width="26" height="26" />
          <span class="nx-side-brand">LensCast</span>
          <button
            type="button"
            class="nx-util-btn"
            onClick={toggleCompact}
            data-tooltip={compact() ? t('next.sidebar.expand') : t('next.sidebar.collapse')}
            data-tooltip-edge='below'
            aria-label={compact() ? t('next.sidebar.expand') : t('next.sidebar.collapse')}
          >
            <Show when={compact()} fallback={<IconChevronLeft size={16} />}>
              <IconChevronRight size={16} />
            </Show>
          </button>
        </div>

        <div class="nx-side-nav">
          <For each={['live', 'media', 'detection', 'logs', 'system'] as RouteName[]}>
            {(name) => {
              const Icon = VIEW_ICONS[name]
              return (
                <button
                  type="button"
                  class="nx-side-item"
                  classList={{ 'nx-side-item-active': view() === name }}
                  onClick={() => {
                    // Sidebar is a way into the gallery too: remember the
                    // screen being left so Escape from Media returns here
                    // (the G// entries already did; the rail did not).
                    if (name === 'media') rememberGalleryOrigin(router.route())
                    router.navigate({ name })
                  }}
                  aria-label={
                    name === 'logs' && unreadCount() > 0
                      ? `${viewLabel(name)} — ${t('events.unreadBadge', { count: unreadCount() })}`
                      : undefined
                  }
                  data-tooltip={viewLabel(name)}
                  data-tooltip-edge={compact() ? 'left' : undefined}
                >
                  <Icon size={18} />
                  <span class="nx-side-item-label">{viewLabel(name)}</span>
                  <Show when={name === 'live' && isLive()}>
                    <span class="nx-side-item-glyph">
                      <Led tone="rec" />
                    </span>
                  </Show>
                  <Show when={name === 'logs' && unreadCount() > 0}>
                    <span class="nx-side-item-glyph">
                      <Badge tone="warning" mono>{unreadCount()}</Badge>
                    </span>
                  </Show>
                </button>
              )
            }}
          </For>
        </div>

        <Show when={state.isRecording()}>
          <div class="nx-side-rec" title={state.recordingTimer.formatElapsed()}>
            <Led tone="rec" />
            <span class="nx-side-rec-label">
              {t('next.rec')} <span class="nx-num">{state.recordingTimer.formatElapsed()}</span>
            </span>
          </div>
        </Show>

        <div class="nx-side-spacer" />

        {/* Vitals dock: battery, thermal, link — three quiet rows.
            Golos labels speak; only the measurements go mono, and the
            tone classes color icon + value (layout.css). */}
        <Show when={state.status()}>
          <div class="nx-side-vitals">
            <Show when={battery()}>
              <div class="nx-vital">
                <span class={`nx-vital-head ${batteryToneClass()}`}>
                  <IconBattery size={13} />
                  <span class="nx-vital-label">{t('next.vitals.battery')}</span>
                  <span class="nx-vital-value nx-num">{battery()!.level}%</span>
                  <Show when={battery()!.isCharging}>
                    <span class="nx-vital-charging">{t('next.vitals.charging')}</span>
                  </Show>
                </span>
              </div>
            </Show>
            <div class="nx-vital">
              <span class={`nx-vital-head ${thermalToneClass()}`}>
                <IconTherm size={13} />
                <span class="nx-vital-label">{t('next.vitals.thermal')}</span>
                <span class="nx-vital-value">{thermalLabel(state.status()?.thermal)}</span>
              </span>
            </div>
            <Show when={quality()}>
              <div class="nx-vital">
                <span class={`nx-vital-head ${linkToneClass()}`}>
                  <IconSignal size={13} />
                  <span class="nx-vital-label">{t('next.vitals.link')}</span>
                  <span class="nx-vital-value nx-num">{linkLabel(quality())}</span>
                </span>
              </div>
            </Show>
          </div>
        </Show>

        {/* Utility row: theme, language, shortcuts, the classic UI switch,
            logout. All carry the same compact style — on mobile only theme,
            exit and logout survive, and none of them can masquerade as a
            view tab anymore. */}
        <div class="nx-side-util">
          <button
            type="button"
            class="nx-util-btn"
            onClick={toggleTheme}
            data-tooltip={theme() === 'dark' ? t('nav.theme.light') : t('nav.theme.dark')}
            aria-label={theme() === 'dark' ? t('nav.theme.light') : t('nav.theme.dark')}
          >
            <Show when={theme() === 'dark'} fallback={<IconMoon size={17} />}>
              <IconSun size={17} />
            </Show>
          </button>

          <div class="nx-util-btn nx-side-locale">
            <IconGlobe size={17} />
            <select
              class="nx-side-locale-select"
              aria-label={t('nav.language')}
              title={t('nav.language')}
              value={locale()}
              onChange={(e) => setLocale(e.currentTarget.value as Locale)}
            >
              <For each={LOCALES}>
                {(code) => <option value={code}>{LOCALE_DISPLAY_NAMES[code]}</option>}
              </For>
            </select>
          </div>

          <button
            type="button"
            class="nx-util-btn nx-util-btn-shortcuts"
            onClick={() => state.setShowShortcuts(true)}
            data-tooltip={t('nav.shortcuts')}
            aria-label={t('nav.shortcuts')}
          >
            <IconKeyboard size={17} />
          </button>

          <button
            type="button"
            class="nx-util-btn"
            onClick={() => ui.set('classic')}
            data-tooltip={t('nav.exitNewUi')}
            aria-label={t('nav.exitNewUi')}
          >
            <IconUndo size={17} />
          </button>

          <Show when={state.authRequired()}>
            <button
              type="button"
              class="nx-util-btn"
              onClick={state.handleLogout}
              data-tooltip={t('nav.logout')}
              aria-label={t('nav.logout')}
            >
              <IconLogout size={17} />
            </button>
          </Show>
        </div>
      </nav>

      <div class="nx-content">
        {/* Telemetry strip: where you are, and what the camera is doing. */}
        <div class="nx-strip">
          <span class="nx-strip-title">{viewLabel(view())}</span>
          <div class="nx-strip-chips">
            <Show when={isLive()}>
              {/* On air — the amber tally (layout.css), never the fault red. */}
              <Badge tone="neutral" class="nx-strip-live">
                <Led tone="rec" />
                {t('next.live')}
              </Badge>
            </Show>

            {/* Channel LEDs — tap to jump to the streaming rack. */}
            <For each={channelCodes()}>
              {(code) => {
                const channel = cachedByKey(channels, (entry) => entry.code, code) as Accessor<ChannelState>
                return (
                  <button
                    type="button"
                    class="nx-chip"
                    classList={{
                      'nx-chip-ok': channelLed(channel()) === 'ok',
                      'nx-chip-warn': channelLed(channel()) === 'warn' || channelLed(channel()) === 'danger',
                    }}
                    onClick={() => router.navigate({ name: 'system', tab: 'streaming' })}
                    title={channel().error || code}
                  >
                    <Led tone={channelLed(channel())} />
                    <span class="nx-num">{code}</span>
                  </button>
                )
              }}
            </For>

            <Show when={txLabel()}>
              <span class="nx-chip nx-chip-metric nx-strip-hide-lg" title={t('next.strip.throughput')}>
                TX <span class="nx-num">{txLabel()}</span>
              </span>
            </Show>
            <Show when={fpsLabel()}>
              <span class="nx-chip nx-chip-metric nx-strip-hide-lg"><span class="nx-num">{fpsLabel()}</span>FPS</span>
            </Show>
            <Show when={clientsLabel() !== null}>
              <span class="nx-chip nx-chip-metric nx-strip-hide-lg">{t('next.strip.clients')} <span class="nx-num">{clientsLabel()}</span></span>
            </Show>

            {/* Live view is excluded: its stage already carries the REC
                chip, and the pair read as two timers on every viewport. */}
            <Show when={state.isRecording() && view() !== 'live'}>
              <span class="nx-chip nx-chip-rec">
                <Led tone="rec" />
                {t('next.rec')} <span class="nx-num">{state.recordingTimer.formatElapsed()}</span>
              </span>
            </Show>

            <Show when={state.status()?.thermal && state.status()!.thermal !== 'NORMAL'}>
              <span class="nx-chip nx-chip-warn nx-strip-hide-sm">
                {thermalLabel(state.status()?.thermal)}
              </span>
            </Show>
            <Show when={h264BadgeText()}>
              {/* Clicking the badge stages the H.264 rung it describes —
                  the header is where an operator on another rung finds
                  the tuning, and the jump lands where its buttons live. */}
              <button
                type="button"
                class="nx-chip nx-chip-metric"
                classList={{ 'nx-chip-warn': h264Tuning.benchmarking() }}
                data-tooltip={t('preview.h264BenchmarkTitle')}
                disabled={h264Tuning.benchmarking()}
                onClick={() => state.choosePlayerMode('h264')}
              >
                {h264BadgeText()}
              </button>
            </Show>
            <Show when={battery()}>
              {/* Critical battery is a fault — red (nx-chip-crit), never
                  the on-air amber that nx-chip-rec carries. */}
              <span class="nx-chip nx-strip-hide-sm" classList={{ 'nx-chip-warn': batteryTone(battery()?.level) === 'warn', 'nx-chip-crit': batteryTone(battery()?.level) === 'danger' }}>
                <span class="nx-num">{battery()!.level}%</span>
              </span>
            </Show>
            <Show when={state.saving()}>
              <span class="nx-chip">{t('next.strip.saving')}…</span>
            </Show>
          </div>
        </div>

        <Show when={state.connectionLost()}>
          <div class="nx-banner-bar nx-banner-bar-danger" role="alert">
            <IconWarning size={15} />
            <span>{t('app.connectionLost')}</span>
          </div>
        </Show>

        <Show when={state.isViewer()}>
          <div class="nx-banner-bar nx-banner-bar-neutral" role="note">
            <IconLock size={15} />
            <span>{t('app.viewerBanner')}</span>
          </div>
        </Show>

        <Show when={view() === 'live'}>
          <LiveView state={state} inspectorLayout={inspectorLayout} />
        </Show>
        <Show when={view() === 'media' || mediaSeen()}>
          <div class="nx-media-keepalive" classList={{ 'nx-media-hidden': view() !== 'media' }}>
            <MediaView state={state} />
          </div>
        </Show>
        <Show when={view() === 'detection'}>
          <DetectionView state={state} />
        </Show>
        <Show when={view() === 'logs'}>
          <LogsView state={state} />
        </Show>
        <Show when={view() === 'system'}>
          <SystemView state={state} />
        </Show>
      </div>

      <Show when={state.showShortcuts()}>
        <ShortcutsOverlay onClose={() => state.setShowShortcuts(false)} />
      </Show>

      {/* The shared clip viewer: deep links and (later) feeds open it above
          any view. Its "Open in Gallery" goes to the media view — offered
          only while that view is not the one underneath. */}
      <MediaViewerOverlay
        canDelete={!state.isViewer()}
        canFavorite={!state.isViewer()}
        confirmDelete
        galleryRoute={view() === 'media' ? undefined : 'media'}
      />

      {/* The persistent live-stream host: owns the one StreamPreview
          instance and re-parents it between the live stage and the mini
          player, so navigating away never tears the stream down. Mounted
          outside every <Show> — it must survive all view switches. */}
      <StreamPipHost state={state} />

      <Toaster />
    </div>
  )
}
