/**
 * The status-banner variant every transport status view resolves to
 * (`rtmpStatusView`, `whipStatusView` — the label/detail/variant triple),
 * plus the variant→tone map both shells' card headers read: four hand-rolled
 * switch cascades (RTMP/WHIP × classic/next) had already duplicated it once,
 * so the mapping lives here instead. The shared push-status ladder
 * (`pushStatusView`) also lives here: RTMP and WHIP differed only in their
 * label sets, so the status→label/detail/variant decision is one function
 * both transports delegate to with their own labels.
 */

export type StatusVariant = 'info' | 'success' | 'warning' | 'error'

export type StatusTone = 'success' | 'warning' | 'danger'

/** The push-status wire names on the status snapshot (absent on pre-push firmware). */
export type PushStatusWire = 'idle' | 'connecting' | 'connected' | 'error'

export interface PushStatusInput {
  /** The transport's `*Status` wire value; undefined on older devices. */
  status: PushStatusWire | undefined
  /** The transport's `*Active` flag — true while the push output runs. */
  active: boolean | undefined
  /** The transport's `*Error` — the readable failure reason. */
  error?: string | null
}

export interface PushStatusView {
  /** One-line state label for the status banner. */
  label: string
  /** The failure reason; empty outside the error state. */
  detail: string
  /** The status-banner variant the card renders. */
  variant: StatusVariant
}

/** The display strings pushStatusView emits — supplied per transport (RTMP/WHIP). */
export interface PushStatusLabelSet {
  idle: string
  connecting: string
  connected: string
  error: string
  pushFailed: string
}

/**
 * Maps a push transport's `{status, active, error}` slice onto its status
 * line. `error` outranks everything, `connecting` outranks a bare `active`
 * (the connect handshake is still in flight), while a bare `active`
 * without a status reads as connected — pre-push firmware omits the
 * fields entirely and lands on idle.
 *
 * Deliberate divergence from Kotlin `PushOutput.phase()` semantics:
 * Kotlin folds status × active into `Reconnecting` (error while the
 * output is on) vs `Refused` (error while it is off). The web mapping is
 * preserved verbatim instead — any `error` status is a plain `Error`
 * regardless of `active`, with no reconnecting/refused distinction. The
 * `active` flag is consulted only on the connected arm below.
 */
export function pushStatusView(input: PushStatusInput, labels: PushStatusLabelSet): PushStatusView {
  if (input.status === 'error') {
    return { label: labels.error, detail: (input.error ?? '').trim() || labels.pushFailed, variant: 'error' }
  }
  if (input.status === 'connecting') {
    return { label: labels.connecting, detail: '', variant: 'warning' }
  }
  if (input.status === 'connected' || (input.active ?? false)) {
    return { label: labels.connected, detail: '', variant: 'success' }
  }
  return { label: labels.idle, detail: '', variant: 'info' }
}

/**
 * The header-chip tone for a variant; null = the resting state (info) —
 * the chip is hidden entirely rather than rendered neutral, so anything
 * showing is worth seeing from across the page.
 */
export function statusTone(variant: StatusVariant): StatusTone | null {
  switch (variant) {
    case 'success': return 'success'
    case 'warning': return 'warning'
    case 'error': return 'danger'
    default: return null
  }
}
