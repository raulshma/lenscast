import { For, Show, createEffect, createSignal, onCleanup } from 'solid-js'
import type { NextState } from './NextState'
import { VIEWER_ROUTE_NAMES, hashRouter, isViewerRoute, toViewerRoute, type RouteName, type ViewerRouteName } from '../../lib/router'
import { rememberGalleryOrigin } from '../../lib/galleryReturn'
import { registerStageSlot } from '../../lib/pipStore'
import { t, type MessageKey } from '../../lib/i18n'
import { IconLive, IconMedia, IconShield, IconLogs, IconLogout, IconWarning } from '../icons'
import { Badge, Toaster, toastFailures } from './ui'
import { MediaViewerOverlay } from '../MediaViewer'
import DetectionView from './views/DetectionView'
import LogsView from './views/LogsView'
import MediaView from './views/MediaView'
import StreamPipHost from './StreamPipHost'

/** What each viewer tab is called and drawn as; which routes exist is lib/router's (VIEWER_ROUTE_NAMES). */
const TAB_SKIN: Record<ViewerRouteName, { label: MessageKey; Icon: typeof IconLive }> = {
  live: { label: 'view.live', Icon: IconLive },
  media: { label: 'view.media', Icon: IconMedia },
  detection: { label: 'view.detection', Icon: IconShield },
  logs: { label: 'view.logs', Icon: IconLogs },
}

/**
 * The viewer shell (issue #40): the screen a read-only session gets, instead
 * of the operator console with its keys refused one by one. One chrome row —
 * the tabs, a quiet note of the session's role, the way out — and under it
 * the picture on the monitoring deck (StreamPreview `monitor`), taking all
 * the room the row leaves. Media, Detection and Logs stay as tabs: all are
 * already read-only for the role (the Logs audit tab is not rendered — the
 * wire denies it), and they are all the console has to offer someone who
 * cannot change anything.
 *
 * The role outranks the stored UI mode (lib/uiMode shellFor), so this shell
 * has no classic skin and no switch back: the dispatcher keeps the next
 * skin on <html> while it is mounted.
 */
export default function ViewerShell(props: { state: NextState }) {
  const state = props.state
  const router = hashRouter()

  // A viewer holds no other screen. Whatever hash brought them here — an
  // operator's bookmark, a notification deep link, a typed path — folds
  // onto the nearest tab one hop after it arrives (toViewerRoute).
  createEffect(() => {
    const route = router.route()
    if (!isViewerRoute(route.name)) router.navigate(toViewerRoute(route))
  })

  const view = (): RouteName => {
    const name = router.route().name
    return isViewerRoute(name) ? name : 'live'
  }

  // Media is keep-alive after its first visit (the console shell's rule):
  // hidden rather than unmounted, so its pager/scroll survive tab switches.
  const [mediaSeen, setMediaSeen] = createSignal(view() === 'media')
  createEffect(() => {
    if (view() === 'media') setMediaSeen(true)
  })

  // Action failures surface as toasts, as in the console: the shell never
  // fails silently.
  toastFailures(state.errorReport)

  // The live stage is a slot: the persistent host's player is re-parented
  // into it (and into the mini-player dock away from Live), never unmounted.
  const stageSlotRef = (el: HTMLDivElement) => {
    registerStageSlot(el)
    onCleanup(() => registerStageSlot(null))
  }

  return (
    <div class="nx-monitor">
      <header class="nx-monitor-bar">
        <nav class="nx-monitor-tabs" aria-label={t('auth.viewer')}>
          <For each={[...VIEWER_ROUTE_NAMES]}>
            {(name) => {
              const { label, Icon } = TAB_SKIN[name]
              return (
                <button
                  type="button"
                  class="nx-side-item"
                  classList={{ 'nx-side-item-active': view() === name }}
                  aria-current={view() === name ? 'page' : undefined}
                  onClick={() => {
                    if (name === 'media') rememberGalleryOrigin(router.route())
                    router.navigate({ name })
                  }}
                >
                  <Icon size={18} />
                  <span class="nx-side-item-label">{t(label)}</span>
                </button>
              )
            }}
          </For>
        </nav>

        {/* The session's role, said once and quietly — a tag, not a warning
            band over the picture: there is nothing here a viewer could break. */}
        <span class="nx-monitor-role">
          <Badge tone="neutral">{t('auth.viewer')}</Badge>
        </span>

        {/* The way out says its name. The console's utility keys are icons
            with a hover bubble; this screen is used on touch, where no
            bubble shows, so the label stands beside the icon like the deck's
            keys. The text names it — no aria-label, no tooltip to repeat it. */}
        <Show when={state.authRequired()}>
          <button type="button" class="nx-util-btn" onClick={state.handleLogout}>
            <IconLogout size={17} />
            <span>{t('nav.logout')}</span>
          </button>
        </Show>
      </header>

      <Show when={state.connectionLost()}>
        <div class="nx-banner-bar nx-banner-bar-danger" role="alert">
          <IconWarning size={15} />
          <span>{t('app.connectionLost')}</span>
        </div>
      </Show>

      <div class="nx-monitor-body">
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
        <Show when={view() === 'live'}>
          <div class="nx-stage-slot" ref={stageSlotRef} />
        </Show>
      </div>

      {/* The shared clip viewer: #/media/<id> deep links open it above the view.
          Its "Open in Gallery" goes to the Media tab — offered only while
          that tab is not the one underneath. */}
      <MediaViewerOverlay
        canDelete={false}
        galleryRoute={view() === 'media' ? undefined : 'media'}
      />

      <StreamPipHost state={state} monitor />

      <Toaster />
    </div>
  )
}
