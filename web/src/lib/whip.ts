// Pure WHIP-push presentation helpers for the WHIP Push settings card — the
// storageForecast pattern: the status snapshot's wire values and the STUN
// field map to display text over plain values, so vitest can pin every
// mapping without a browser.

import { pushStatusView, type PushStatusInput, type PushStatusLabelSet, type PushStatusView } from './statusVariant'
import type { MessageKey } from '../i18n/en'

export const WHIP_STATUS_LABELS_EN: PushStatusLabelSet = {
  idle: 'Idle',
  connecting: 'Connecting…',
  connected: 'Connected',
  error: 'Error',
  pushFailed: 'WHIP push failed',
}

/** Localized WHIP status labels via `tr` (the i18n `t`). Skins call this inside their status accessor — per call, no memo — so locale stays reactive. */
export function localizedWhipLabels(tr: (key: MessageKey) => string): PushStatusLabelSet {
  return {
    idle: tr('status.idle'),
    connecting: tr('status.connecting'),
    connected: tr('status.connected'),
    error: tr('status.error'),
    pushFailed: tr('whip.pushFailed'),
  }
}

/**
 * Maps the WHIP slice of the status snapshot onto the card's status line
 * via the shared `pushStatusView` ladder with WHIP's labels. The default
 * labels keep the pure-English behavior the tests pin; the card passes
 * localized ones.
 */
export function whipStatusView(
  input: PushStatusInput,
  labels: PushStatusLabelSet = WHIP_STATUS_LABELS_EN,
): PushStatusView {
  return pushStatusView(input, labels)
}

export interface WhipStunFieldView {
  /** The input's placeholder — the StreamDefaults default server. */
  placeholder: string
  /** The field's hint line; a validation warning replaces the neutral hint. */
  hint: string
  /** True when the typed value carries a scheme the server would reject. */
  invalid: boolean
}

/** The hint strings whipStunField emits — overridden by the i18n caller. */
export interface WhipStunHintSet {
  invalid: string
  present: string
  /** May carry a {default} placeholder interpolated with defaultStun. */
  empty: string
}

export const WHIP_STUN_HINTS_EN: WhipStunHintSet = {
  invalid: 'Enter a bare host[:port] — drop the scheme; the server assembles the stun: URI.',
  present: 'One STUN server for one-shot ICE gathering.',
  empty: 'Empty means host candidates only (LAN-only reachability); set a STUN server when pushing across the internet.',
}

/** Localized WHIP STUN hints via `tr`. Skins call this inside their field accessor — per call, no memo — so locale stays reactive. */
export function localizedWhipHints(tr: (key: MessageKey) => string): WhipStunHintSet {
  return {
    invalid: tr('whip.stunInvalid'),
    present: tr('whip.stunSet'),
    empty: tr('whip.stunEmpty'),
  }
}

/**
 * The STUN field's placeholder/hint/validation state. The server takes a
 * bare `host[:port]` (it assembles the `stun:` URI for iceServers itself),
 * so a pasted `stun:` or `https://` prefix is flagged before the save — and
 * a blank value is valid: it means no iceServers, i.e. host candidates only
 * (LAN-only reachability). The blank-default world (the shipped default) has
 * no server to show as the placeholder, so an example stands in.
 */
export function whipStunField(value: string, defaultStun: string, hints: WhipStunHintSet = WHIP_STUN_HINTS_EN): WhipStunFieldView {
  const trimmed = value.trim()
  const invalid = /^(stun|stuns|http|https):/i.test(trimmed)
  return {
    placeholder: defaultStun || 'stun.example.com:3478',
    invalid,
    hint: invalid
      ? hints.invalid
      : trimmed
        ? hints.present
        : hints.empty.replace('{default}', defaultStun),
  }
}
