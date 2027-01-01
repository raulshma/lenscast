import type { useAppState } from '../../hooks/useAppState'

/**
 * The dispatcher-owned state instance, shared by both shells. Views read the
 * same accessors the classic shell does — one poll ladder, one SSE stream,
 * no duplication.
 */
export type NextState = ReturnType<typeof useAppState>

/**
 * The state accessors StreamPreview always reads — spelled once so the two
 * mounting sites (the legacy shell's stage and the next shell's persistent
 * re-parenting host) cannot drift apart in the player plumbing. The shells
 * add only their own skin: `stripOverlay`, the motion overlay
 * (`MotionOverlayPicture`, in both — only its `active` verdict differs), and,
 * in legacy, the fullscreen lift.
 */
export function streamPreviewProps(state: NextState) {
  return {
    status: state.status,
    previewVisible: state.previewVisible,
    streamNonce: state.streamNonce,
    streamActionLoading: state.streamActionLoading,
    isRecording: state.isRecording,
    captureMsg: state.captureMsg,
    liveAudioStatus: state.liveAudioStatus,
    recordingTimer: state.recordingTimer,
    playerMode: state.playerMode,
    playerNotice: state.playerNotice,
    setPlayerMode: state.setPlayerMode,
    choosePlayerMode: state.choosePlayerMode,
    handleCapture: state.handleCapture,
    handleStartWebStream: state.handleStartWebStream,
    handleStopWebStream: state.handleStopWebStream,
    handleStartRtspStream: state.handleStartRtspStream,
    handleStopRtspStream: state.handleStopRtspStream,
    setPreviewVisible: state.setPreviewVisible,
    connectionLost: state.connectionLost,
  }
}

/** System and the live inspector share the same listener actions and settings writers. */
export function streamingCardProps(state: NextState) {
  return {
    status: state.status,
    streamActionLoading: state.streamActionLoading,
    handleStartRtspStream: state.handleStartRtspStream,
    handleStopRtspStream: state.handleStopRtspStream,
    readOnly: state.isViewer,
    settings: state.settings,
    updateStreamingAndSave: state.updateStreamingAndSave,
    updateStreamingDebounced: state.updateStreamingDebounced,
    setRecordingConfigAudio: (v: boolean) => state.setRecordingConfig({ ...state.recordingConfig(), includeAudio: v }),
  }
}
