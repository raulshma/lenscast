import { createSignal } from 'solid-js'
import type { MaskingZone, MotionZone } from '../types'
import { maskingZoneEditKind, motionZoneEditKind, type AnyEditableZone, type ZoneEditKind } from './zoneEditKind'
import type { ZoneEditSession } from '../components/next/views/live/masking/zoneEditSession'

// Module-level zone-editor store — the pipStore pattern: "the user is
// editing zones on the Live stage" is shared state, not one view's. The
// entry points (the Privacy Masking panel's "Edit zones", the Security
// panel's, the Live inspector's) arm it from wherever they sit; the Live
// view answers it by creating the editor (zoneEditSession.ts) and
// publishing it here, so every other surface — the stage's chrome, the
// persistent stream host — can tell that an edit is running without
// prop-drilling it.
//
// Arming and owning are two steps on purpose. startZoneEdit only records
// the intent — it does not navigate and creates nothing — so an entry
// point can arm first and route to Live second, and the Live view finds
// the request waiting however long the route change takes.
//
// The store is kind-agnostic: it holds whichever kind of zone edit is in
// progress (masking or motion). Readers that only care that *an* edit is
// running — the stage, the stream host — use zoneEditActive(); readers
// that care that *the masking editor* is running keep maskEditActive().

/** What an armed edit asks for: which kind of zones, and which zone to select first. */
export interface ZoneEditRequest {
  readonly kind: ZoneEditKind<AnyEditableZone>
  /** The zone to select when the editor opens; null when none was named. */
  readonly focusZoneId: string | null
}

const [request, setRequest] = createSignal<ZoneEditRequest | null>(null)

/** True from the entry point's click until the editor finishes or its owner ends the edit. */
export function zoneEditActive(): boolean {
  return request() !== null
}

/** The armed request's kind, or null when no edit is in progress. */
export function zoneEditKind(): ZoneEditKind<AnyEditableZone> | null {
  return request()?.kind ?? null
}

/** True while the edit in progress is `kind`'s. */
export function zoneEditKindIs(kind: ZoneEditKind<AnyEditableZone>): boolean {
  return request()?.kind === kind
}

/**
 * The zone the armed request names for `kind`'s editor to select first —
 * null when nothing is armed, the armed edit is another kind's, or none was
 * named. A motion request can therefore never leak its focus into a masking
 * session, or the reverse.
 */
export function zoneEditFocusZoneId(kind: ZoneEditKind<AnyEditableZone>): string | null {
  const current = request()
  if (!current || current.kind !== kind) return null
  return current.focusZoneId
}

/**
 * Arm an edit of `kind`'s zones: the Live view should open the zone editor
 * over its stage. Names the zone to select first when `zoneId` is given; a
 * new request replaces the previous one's focus. Arms the store only — no
 * navigation, nothing created.
 */
export function startZoneEdit(kind: ZoneEditKind<AnyEditableZone>, zoneId?: string): void {
  setRequest({ kind, focusZoneId: zoneId ?? null })
}

/** End the edit (the editor's Done, or its owner tearing it down). Leaves the published session to its owner. */
export function endZoneEdit(): void {
  setRequest(null)
}

// ── The masking kind ──
// The original names, kept: the masking editor's entry points and readers
// were here first, and a mechanical rename would touch nine test files to
// say the same thing.

/** True while the edit in progress is the masking kind. */
export function maskEditActive(): boolean {
  return zoneEditKindIs(maskingZoneEditKind)
}

/** The masking zone "Edit zones" was clicked for — the editor selects it first. Null when none was named. */
export function maskEditFocusZoneId(): string | null {
  return zoneEditFocusZoneId(maskingZoneEditKind)
}

/** Arm the masking editor. See startZoneEdit. */
export function startMaskEdit(zoneId?: string): void {
  startZoneEdit(maskingZoneEditKind, zoneId)
}

/** Arm the motion-zone editor — the Security panel's "Edit zones". See startZoneEdit. */
export function startMotionEdit(zoneId?: string): void {
  startZoneEdit(motionZoneEditKind, zoneId)
}

/** Kept for the masking editor's existing callers; the same as endZoneEdit. */
export const endMaskEdit = endZoneEdit

// ── The published session ──

/** A mounted editor of either kind — what the store holds when it does not care which. */
export type AnyZoneEditSession = ZoneEditSession<MaskingZone> | ZoneEditSession<MotionZone>

const [session, setSession] = createSignal<AnyZoneEditSession | null>(null)

/** The mounted editor's controller; null while no editor is mounted. */
export function zoneEditSession(): AnyZoneEditSession | null {
  return session()
}

/** True for a session of the masking kind; narrows the union to it. */
export function isMaskingSession(session: AnyZoneEditSession | null): session is ZoneEditSession<MaskingZone> {
  return session !== null && session.kind === maskingZoneEditKind
}

/** True for a session of the motion kind; narrows the union to it. */
export function isMotionSession(session: AnyZoneEditSession | null): session is ZoneEditSession<MotionZone> {
  return session !== null && session.kind === motionZoneEditKind
}

/** The published session when it is the masking kind's, else null. */
export function maskEditSession(): ZoneEditSession<MaskingZone> | null {
  const current = session()
  return isMaskingSession(current) ? current : null
}

/** The Live view publishes the editor it created, and clears it on cleanup. */
export function setZoneEditSession(next: AnyZoneEditSession | null): void {
  setSession(next)
}

/** Kept for the masking editor's existing callers. */
export const setMaskEditSession = setZoneEditSession

/** Reset the module singletons between tests. */
export function resetMaskEditStoreForTests(): void {
  setRequest(null)
  setSession(null)
}
