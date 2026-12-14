// Pure RTMP-push presentation helpers for the RTMP Push settings card — the
// whip.ts pattern: the status snapshot's wire values and the push-target
// field map to display text over plain values, so vitest can pin every
// mapping without a browser.

import { pushStatusView, type PushStatusInput, type PushStatusLabelSet, type PushStatusView } from './statusVariant'
import type { MessageKey } from '../i18n/en'

export const RTMP_STATUS_LABELS_EN: PushStatusLabelSet = {
  idle: 'Idle',
  connecting: 'Connecting…',
  connected: 'Connected',
  error: 'Error',
  pushFailed: 'RTMP push failed',
}

/** Localized RTMP status labels via `tr` (the i18n `t`). Skins call this inside their status accessor — per call, no memo — so locale stays reactive. */
export function localizedRtmpLabels(tr: (key: MessageKey) => string): PushStatusLabelSet {
  return {
    idle: tr('status.idle'),
    connecting: tr('status.connecting'),
    connected: tr('status.connected'),
    error: tr('status.error'),
    pushFailed: tr('rtmp.pushFailed'),
  }
}

/**
 * Maps the RTMP slice of the status snapshot onto the card's status line
 * via the shared `pushStatusView` ladder with RTMP's labels. The default
 * labels keep the pure-English behavior the tests pin; the card passes
 * localized ones.
 */
export function rtmpStatusView(
  input: PushStatusInput,
  labels: PushStatusLabelSet = RTMP_STATUS_LABELS_EN,
): PushStatusView {
  return pushStatusView(input, labels)
}

export interface RtmpUrlFieldView {
  /** The field's hint line; a validation warning replaces the neutral hint. */
  hint: string
  /** True when the typed value carries a scheme or host the server would reject. */
  invalid: boolean
  /** False when empty or malformed — the Start button stays disabled. */
  valid: boolean
}

/** `rtmp://` or `rtmps://` — everything else (https:, plain host, rtsp:) is refused. */
const RTMP_SCHEME = /^rtmps?:\/\//i

/** The hint strings rtmpUrlField emits — overridden by the i18n caller. */
export interface RtmpHintSet {
  empty: string
  scheme: string
  host: string
  ok: string
}

export const RTMP_HINTS_EN: RtmpHintSet = {
  empty: 'Paste the push target from your streaming server, e.g. rtmp://ingest.example.com/live/stream-key — saved once, never echoed back.',
  scheme: 'Start with rtmp:// or rtmps:// — the server refuses any other scheme.',
  host: 'The URL needs a host — rtmp:///path is missing where to publish.',
  ok: 'Prefer rtmps:// when the server supports TLS — the stream key rides in the URL.',
}

/** Localized RTMP URL hints via `tr`. Skins call this inside their field accessor — per call, no memo — so locale stays reactive. */
export function localizedRtmpHints(tr: (key: MessageKey) => string): RtmpHintSet {
  return {
    empty: tr('rtmp.hintEmpty'),
    scheme: tr('rtmp.hintScheme'),
    host: tr('rtmp.hintHost'),
    ok: tr('rtmp.hintOk'),
  }
}

/**
 * The push-target field's hint/validation state. Client-side the check is
 * intentionally shallow — scheme plus a non-empty host — because the
 * server's authoritative RtmpUrl.parse runs at start time; a blank value is
 * not flagged as an error: the field is write-only (the stream key is
 * embedded in the URL, so responses never carry it) and starts blank
 * whether or not the device holds a stored URL.
 */
export function rtmpUrlField(value: string, hints: RtmpHintSet = RTMP_HINTS_EN): RtmpUrlFieldView {
  const trimmed = value.trim()
  if (!trimmed) {
    return {
      hint: hints.empty,
      invalid: false,
      valid: false,
    }
  }
  if (!RTMP_SCHEME.test(trimmed)) {
    return {
      hint: hints.scheme,
      invalid: true,
      valid: false,
    }
  }
  // Host = everything between the scheme (and any user:pass@ userinfo) and
  // the first path/query separator.
  const authority = trimmed.replace(RTMP_SCHEME, '').split(/[/?]/, 1)[0]
  const host = authority.includes('@') ? authority.slice(authority.lastIndexOf('@') + 1) : authority
  if (!host) {
    return {
      hint: hints.host,
      invalid: true,
      valid: false,
    }
  }
  return {
    hint: hints.ok,
    invalid: false,
    valid: true,
  }
}
