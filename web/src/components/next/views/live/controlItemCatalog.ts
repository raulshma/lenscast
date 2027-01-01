import type { Component } from 'solid-js'
import type { MessageKey } from '../../../../i18n/en'
import { INSPECTOR_SECTIONS } from './inspectorRegistry'
import { CONTROL_FIELDS, type ControlFieldProps } from '../system/cards/fields'

export { CONTROL_FIELDS }

/**
 * One pinnable control id, complete: its section, label and search keywords,
 * whether a custom section may pin it (`custom`), and the field component
 * that renders it (`field`, present exactly when `custom` is). The id list
 * lives in `inspectorRegistry` (builtin sections) plus `capture.snapshot`
 * below; `custom`/`field` are derived from `CONTROL_FIELDS` in
 * `cards/fields.tsx`, so adding a setting is one field + one record entry —
 * a completeness test pins this against the registry and the exclusion list.
 */
export interface ControlItemDefinition {
  id: string
  sectionId: string
  labelKey: MessageKey | undefined
  keywords: readonly string[]
  custom: boolean
  field?: Component<ControlFieldProps>
}

/**
 * Items with NO field, each with its reason — the catalog-twin of
 * `CameraFieldCatalog.excludedDomainFields`: an explicit declaration, not an
 * omission. Every non-custom catalog id must appear here (and only here);
 * the registry-completeness test fails on an undeclared omission either way.
 * Most are genuinely panel-only: the control is a whole panel, a status
 * banner, or a field gated on a sibling the custom surface does not carry.
 */
export const FIELD_EXCLUSIONS: Readonly<Record<string, string>> = {
  'clients.list': 'panel-only: the ClientsPanel list (kick actions) is not a setting field',
  'storage.summary': 'panel-only: StoragePanel forecast/status block',
  'storage.retention': 'panel-only: StoragePanel retention controls with quota context',
  'storage.quota': 'panel-only: StoragePanel quota display/control block',
  'system.diagnostics': 'panel-only: SystemInfoPanel diagnostics block',
  'system.reset-camera': 'panel-only: SystemInfoPanel action with confirmation flow',
  'system.restart': 'panel-only: SystemInfoPanel action with confirmation flow',
  'lens.select': 'panel-only: LensPanel chip row bound to the lens list + select handler, not a settings field',
  'effects.sceneMode': 'not custom-eligible: rendered inside EffectsPanel; the custom surface pins its sibling effects fields only',
  'overlay.timestamp': 'panel-context-gated: only meaningful while overlay.enabled is on (OverlayPanel owns the gate)',
  'overlay.branding': 'panel-context-gated: only meaningful while overlay.enabled is on (OverlayPanel owns the gate)',
  'overlay.status': 'panel-context-gated: only meaningful while overlay.enabled is on (OverlayPanel owns the gate)',
  'overlay.illuminance': 'panel-context-gated: only meaningful while overlay.enabled is on (OverlayPanel owns the gate)',
  'overlay.customText': 'panel-context-gated: only meaningful while overlay.enabled is on (OverlayPanel owns the gate)',
  'overlay.style': 'panel-context-gated: only meaningful while overlay.enabled is on (OverlayPanel owns the gate)',
  'masking.zones': 'panel-only: the zone list/editor lives in PrivacyMaskingPanel; custom pins masking.enabled/masking.edit',
  'interval.status': 'panel-only: IntervalCapturePanel status banner (the custom start-stop field carries its own running hint)',
  'interval.config': 'panel-only: interval/total/flash config sliders frozen while a run is live (IntervalCapturePanel)',
  'recording.status': 'panel-only: RecordingPanel status/scheduled banners with timer formatting',
  'recording.duration': 'panel-only: duration/repeat/schedule-draft sliders; the draft is the panel start choreography',
  'watchdog.enabled': 'not custom-eligible: rendered inside WatchdogPanel with its diagnostic siblings',
  'watchdog.fsiResume': 'not custom-eligible: rendered inside WatchdogPanel with its diagnostic siblings',
  'watchdog.mjpegReap': 'not custom-eligible: rendered inside WatchdogPanel with its diagnostic siblings',
  'watchdog.crashGuard': 'not custom-eligible: rendered inside WatchdogPanel with its diagnostic siblings',
  'watchdog.heartbeat': 'not custom-eligible: rendered inside WatchdogPanel with its diagnostic siblings',
  'streaming.httpsEnabled': 'not custom-eligible: HttpsCard toggle only; never offered as a pinned live control',
  'streaming.bindAddress': 'not custom-eligible: HttpsCard bind selector only (issue #44); never offered as a pinned live control',
  'streaming.rtspBindAddress': 'not custom-eligible: RtspCard bind selector only (issue #44); never offered as a pinned live control',
  'timeline.recordings': 'panel-only: RecordingTimelinePanel (24h timeline)',
  'multicam.list': 'panel-only: MultiCamPanel tile deck',
  'share.links': 'panel-only: SharePanel link list',
  'push.enabled': 'not custom-eligible: PushPanel toggle with subscription state beside it',
  'push.subscription': 'panel-only: PushPanel subscription management',
  'unifiedpush.enabled': 'not custom-eligible: UnifiedPushPanel toggle with endpoint state beside it',
  'unifiedpush.subscription': 'panel-only: UnifiedPushPanel pairing management',
  'mqtt.enabled': 'not custom-eligible: MqttPanel toggle with connection config beside it',
  'mqtt.connection': 'panel-only: MqttPanel connection status/config block',
  'events.list': 'panel-only: Logs view Detection Events tab',
  'detection.stats': 'panel-only: StatsPanel diagnostics',
  'security.alerts': 'not custom-eligible: SecurityPanel alerts group (quiet hours + tamper siblings)',
  'security.deterrence': 'not custom-eligible: SecurityPanel auto-deterrence group; the manual siren/torch verbs are fields',
  'security.webhook': 'not custom-eligible: SecurityPanel webhook URL/headers block beside the toggle',
  'automation.rules': 'panel-only: AutomationPanel rule editor',
  'automation.test': 'panel-only: AutomationPanel test arm/restore flow',
  'auth.config': 'panel-only: AuthPanel credential forms',
  'backup.config': 'panel-only: BackupPanel scheduling/config block',
  'configBackup.actions': 'panel-only: ConfigBackupPanel export/import actions',
  'audit.list': 'panel-only: Logs view Audit Log tab',
}

const ITEM_LABEL_KEYS: Readonly<Record<string, MessageKey>> = {
  'channels.status': 'next.channels',
  'clients.list': 'clients.slotsTitle',
  'storage.summary': 'storage.forecast',
  'storage.retention': 'storage.keepCaptures',
  'storage.quota': 'storage.quota',
  'masking.enabled': 'privacy.enable',
  'masking.zones': 'privacy.zones',
  'masking.edit': 'privacy.editZones',
  'system.diagnostics': 'system.title',
  'system.reset-camera': 'system.resetCamera',
  'system.restart': 'system.restart',
  'lens.select': 'system.section.lens',
  'exposure.compensation': 'exposure.compensation',
  'exposure.iso': 'exposure.iso',
  'exposure.time': 'exposure.time',
  'focus.mode': 'focus.mode',
  'focus.distance': 'focus.distance',
  'whiteBalance.preset': 'wb.title',
  'whiteBalance.temperature': 'wb.temp',
  'zoomFrame.zoom': 'zoomframe.zoom',
  'zoomFrame.frameRate': 'zoomframe.frameRate',
  'zoomFrame.resolution': 'common.resolution',
  'zoomFrame.rotation': 'zoomframe.rotation',
  'zoomFrame.orientationLocked': 'zoomframe.orientationLocked',
  'effects.stabilization': 'effects.stabilization',
  'effects.hdr': 'effects.hdr',
  'effects.sceneMode': 'effects.scene',
  'nightVision.mode': 'nightvision.title',
  'photoCapture.resolution': 'photoCapture.resolution',
  'photoCapture.aspectRatio': 'photoCapture.aspectRatio',
  'photoCapture.jpegQuality': 'photoCapture.jpegQuality',
  'photoCapture.maximizeQuality': 'photoCapture.maximizeQuality',
  'photoCapture.rawEnabled': 'photoCapture.rawEnabled',
  'overlay.enabled': 'overlay.enable',
  'overlay.timestamp': 'overlay.timestamp',
  'overlay.branding': 'overlay.branding',
  'overlay.status': 'overlay.status',
  'overlay.illuminance': 'overlay.illuminance',
  'overlay.customText': 'overlay.custom',
  'overlay.style': 'next.inspector.item.overlay.style',
  'interval.status': 'interval.running',
  'interval.config': 'interval.interval',
  'interval.start-stop': 'interval.start',
  'recording.status': 'common.status',
  'recording.start-stop': 'recording.start',
  'recording.audio': 'recording.audio',
  'recording.quality': 'recording.quality',
  'recording.duration': 'recording.duration',
  'watchdog.enabled': 'watchdog.enable',
  'watchdog.fsiResume': 'watchdog.fsiResume',
  'watchdog.crashGuard': 'watchdog.crashGuard',
  'watchdog.heartbeat': 'watchdog.heartbeat',
  'watchdog.mjpegReap': 'watchdog.mjpegReap',
  'streaming.webEnabled': 'webstream.enable',
  'streaming.webQuality': 'webstream.jpegQuality',
  'streaming.resolution': 'webstream.resolution',
  'streaming.videoBitrate': 'video.streamRate',
  'streaming.adaptiveEncoded': 'webstream.adaptiveEncoded',
  'streaming.recordingBitrate': 'video.recordingRate',
  'streaming.skinSmoothing': 'video.smoothing',
  'streaming.adaptiveBitrate': 'webstream.adaptive',
  'streaming.audioEnabled': 'audio.includeLive',
  'streaming.rtspEnabled': 'rtsp.enable',
  'streaming.whipEnabled': 'whip.enable',
  'streaming.rtmpEnabled': 'rtmp.enable',
  'streaming.httpsEnabled': 'https.serve',
  'streaming.bindAddress': 'https.bind',
  'streaming.rtspBindAddress': 'rtsp.bind',
  'streaming.keepAwake': 'keepawake.enable',
  'timeline.recordings': 'timeline.title',
  'multicam.list': 'multicam.title',
  'share.links': 'share.title',
  'push.enabled': 'push.title',
  'push.subscription': 'next.inspector.item.push.subscription',
  'unifiedpush.enabled': 'unifiedPush.title',
  'unifiedpush.subscription': 'next.inspector.item.unifiedpush.subscription',
  'mqtt.enabled': 'mqtt.title',
  'mqtt.connection': 'common.status',
  'events.list': 'events.title',
  'detection.stats': 'stats.title',
  'security.motion': 'security.motion',
  'security.motionSensitivity': 'security.sensitivity',
  'security.sound': 'security.sound',
  'security.ml': 'security.ml',
  'security.alerts': 'security.localAlerts',
  'security.deterrence': 'security.deterrence',
  'security.webhook': 'security.webhook',
  'security.siren': 'security.sirenOn',
  'security.torch': 'preview.torch',
  'security.testAlert': 'security.sendTestAlert',
  'automation.rules': 'automation.title',
  'automation.test': 'next.inspector.item.automation.test',
  'auth.config': 'auth.title',
  'backup.config': 'backup.title',
  'configBackup.actions': 'config.title',
  'audit.list': 'audit.title',
  'capture.snapshot': 'next.inspector.item.capture.snapshot',
}

function definitionFor(id: string, sectionId: string, keywords: readonly string[]): ControlItemDefinition {
  const field = CONTROL_FIELDS[id]
  return {
    id,
    sectionId,
    // No synthesized fallback key: an item with no entry above has no label
    // key (labelKey undefined, rendered as its raw id) instead of naming a
    // `next.inspector.item.<id>` key that may not exist in the catalogs.
    labelKey: ITEM_LABEL_KEYS[id],
    keywords: [id, ...keywords],
    custom: field != null,
    field,
  }
}

const BUILTIN_ITEMS: ControlItemDefinition[] = INSPECTOR_SECTIONS.flatMap((section) =>
  section.itemIds.map((id) => definitionFor(id, section.id, section.keywords)),
)

export const CONTROL_ITEMS: readonly ControlItemDefinition[] = [
  ...BUILTIN_ITEMS,
  definitionFor('capture.snapshot', 'capture', ['snapshot', 'photo', 'capture']),
]

const ITEM_BY_ID = new Map(CONTROL_ITEMS.map((item) => [item.id, item]))

export function controlItem(itemId: string): ControlItemDefinition | undefined {
  return ITEM_BY_ID.get(itemId)
}

export function customControlItems(): ControlItemDefinition[] {
  return CONTROL_ITEMS.filter((item) => item.custom)
}
