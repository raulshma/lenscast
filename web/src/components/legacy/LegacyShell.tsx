import { Show, createSignal } from 'solid-js'
import type { useAppState } from '../../hooks/useAppState'
import { streamPreviewProps } from '../next/NextState'
import type { ThemeMode } from '../../hooks/useTheme'
import { viewerTarget } from '../../lib/viewerStore'
import { motionOverlayShown } from '../../lib/motionOverlayStore'
import { t } from '../../lib/i18n'
import { uiModeStore } from '../../lib/uiMode'
import Navbar from '../Navbar'
import StreamPreview from '../StreamPreview'
import MotionOverlayPicture from '../MotionOverlayPicture'
import CameraControlsStrip from '../CameraControlsStrip'
import SettingsPanel from '../SettingsPanel'
import AppSettingsPanel from '../AppSettingsPanel'
import ClientsCard from '../ClientsCard'
import MultiCamCard from '../MultiCamCard'
import ShareCard from '../ShareCard'
import ShortcutsOverlay from '../ShortcutsOverlay'
import { MediaViewerOverlay } from '../MediaViewer'
import Gallery from '../../Gallery'

interface Props {
  state: ReturnType<typeof useAppState>
  theme: () => ThemeMode
  toggleTheme: () => void
}

/**
 * The classic dashboard shell — the UI the app shipped before the console
 * (NextShell) became the default — moved verbatim from App.tsx when the
 * shell dispatcher landed. It owns the two-pane layout, the classic theme
 * toggle wiring, and all classic overlays.
 *
 * It is in maintenance (issue #42): kept working, given no new work, and
 * due to be removed in a future release — which the strip under its navbar
 * says, with the way to the default UI beside it. Two things were added
 * after the move: that notice with the opt-in pill in the Navbar, and the
 * motion overlay, which the picture draws as the console's stage does.
 */
export default function LegacyShell(props: Props) {
  const state = props.state

  // True while a higher overlay owns Escape (shortcuts help, the shared media
  // viewer, the full-screen preview) — the gallery defers its own Escape
  // handling then.
  const [previewFullscreen, setPreviewFullscreen] = createSignal(false)
  const overlayActive = () => state.showShortcuts() || viewerTarget() != null || previewFullscreen()

  return (
    <>
      <Navbar
        status={state.status}
        saving={state.saving}
        authRequired={state.authRequired}
        handleLogout={state.handleLogout}
        setShowGallery={state.setShowGallery}
        onShowShortcuts={() => state.setShowShortcuts(true)}
        theme={props.theme}
        toggleTheme={props.toggleTheme}
      />

      {/* A standing fact, not an interruption: the classic dashboard gets
          maintenance fixes only and will be removed in a future release. It
          sits in the flow under the navbar — a row the layout gives it, not
          a fixed strip over the header — and there is nothing to dismiss,
          because the fact does not go away; only the way out is offered. */}
      <div class="classic-deprecated-banner" role="note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
          <path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z" />
          <line x1="12" y1="9" x2="12" y2="13" />
          <line x1="12" y1="17" x2="12.01" y2="17" />
        </svg>
        <span>{t('classic.deprecated')}</span>
        <button type="button" class="classic-deprecated-switch" onClick={() => uiModeStore().set('next')}>
          {t('classic.switchDefault')}
        </button>
      </div>

      <Show when={state.connectionLost()}>
        <div class="connection-lost-banner" role="alert">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z" />
            <line x1="12" y1="9" x2="12" y2="13" />
            <line x1="12" y1="17" x2="12.01" y2="17" />
          </svg>
          <span>{t('app.connectionLost')}</span>
        </div>
      </Show>

      <Show when={state.isViewer()}>
        <div class="connection-lost-banner" role="note">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <rect x="3" y="11" width="18" height="11" rx="2" />
            <path d="M7 11V7a5 5 0 0110 0v4" />
          </svg>
          <span>{t('app.viewerBanner')}</span>
        </div>
      </Show>

      <main class="main-layout">
        {/* The motion overlay, on the picture as on the console's stage: the
            action bar's switch (StreamPreview) writes the store, and the
            picture slot draws it — the same wiring the console's host
            mounts. The classic shell has one picture, so it is always the
            stage. */}
        <StreamPreview
          {...streamPreviewProps(state)}
          stripOverlay={() => (
            <CameraControlsStrip
              status={state.status}
              lenses={state.lenses}
              settings={state.settings}
              isViewer={state.isViewer}
              updateCamera={state.updateCamera}
              updateStreamingDebounced={state.updateStreamingDebounced}
              handleSelectLens={state.handleSelectLens}
            />
          )}
          pictureOverlay={(media) => (
            <MotionOverlayPicture
              active={motionOverlayShown}
              media={media}
              detectionOn={() => state.settings()?.streaming.motionDetectionEnabled ?? true}
            />
          )}
          onFullscreenChange={setPreviewFullscreen}
        />

        <SettingsPanel
          settings={state.settings}
          status={state.status}
          lenses={state.lenses}
          error={state.error}
          updateCamera={state.updateCamera}
          updateStreamingAndSave={state.updateStreamingAndSave}
          updateStreamingDebounced={state.updateStreamingDebounced}
          handleSelectLens={state.handleSelectLens}
          handleResetDefaults={state.handleResetDefaults}
          intervalConfig={state.intervalConfig}
          setIntervalConfig={state.setIntervalConfig}
          intervalRunning={state.intervalRunning}
          intervalCompleted={state.intervalCompleted}
          intervalPending={state.intervalPending}
          handleStartIntervalCapture={state.handleStartIntervalCapture}
          handleStopIntervalCapture={state.handleStopIntervalCapture}
          recordingConfig={state.recordingConfig}
          setRecordingConfig={state.setRecordingConfig}
          isRecording={state.isRecording}
          isScheduled={state.isScheduled}
          scheduledStartTimeMs={state.scheduledStartTimeMs}
          recordingPending={state.recordingPending}
          recordingTimer={state.recordingTimer}
          handleStartRecording={state.handleStartRecording}
          handleStopRecording={state.handleStopRecording}
          activeTab={state.activeTab}
          setActiveTab={state.setActiveTab}
        >
          <AppSettingsPanel
            handleStartRtspStream={state.handleStartRtspStream}
            handleStopRtspStream={state.handleStopRtspStream}
            settings={state.settings}
            status={state.status}
            streamActionLoading={state.streamActionLoading}
            updateStreamingAndSave={state.updateStreamingAndSave}
            updateStreamingDebounced={state.updateStreamingDebounced}
            setRecordingConfigAudio={(v) => state.setRecordingConfig({ ...state.recordingConfig(), includeAudio: v })}
            handleStartWhip={state.handleStartWhip}
            handleStopWhip={state.handleStopWhip}
            handleStartRtmp={state.handleStartRtmp}
            handleStopRtmp={state.handleStopRtmp}
            readOnly={state.isViewer}
          />
          <ClientsCard readOnly={state.isViewer} />
          <MultiCamCard />
          <ShareCard />
        </SettingsPanel>
      </main>

      <Show when={state.showGallery()}>
        <Gallery
          onClose={() => state.setShowGallery(false)}
          readOnly={state.isViewer}
          overlayActive={overlayActive}
        />
      </Show>

      {/* The shared clip viewer: event-feed "View clip", timeline
          segments, and #/gallery/<id> deep links all open here. Its "Open in
          Gallery" opens the gallery overlay — offered only while that
          overlay is down. */}
      <MediaViewerOverlay
        canDelete={!state.isViewer()}
        galleryRoute={state.showGallery() ? undefined : 'gallery'}
      />

      <Show when={state.showShortcuts()}>
        <ShortcutsOverlay onClose={() => state.setShowShortcuts(false)} />
      </Show>
    </>
  )
}
