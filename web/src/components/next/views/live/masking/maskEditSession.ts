import { maskingZoneEditKind } from '../../../../../lib/zoneEditKind'
import type { MaskingZone } from '../../../../../types'
import type { NextState } from '../../../NextState'
import {
  createZoneEditSession,
  type ZoneEditGesture,
  type ZoneEditSession,
  type ZoneEditSessionOptions,
  type ZoneEditState,
} from './zoneEditSession'

/**
 * The masking-zone editor — the generic zone editor (zoneEditSession.ts)
 * bound to the masking kind. Every name the masking editor's picture layer,
 * inspector and tests have always used is kept, as an alias of the generic
 * one specialized on [MaskingZone], so they read as before.
 */

/** The slice of NextState the editor reads and drives; the app's whole state object satisfies it. */
export type MaskEditState = ZoneEditState

/** What a command may change on a masking zone. The id is the zone's identity and never moves. */
export type MaskEditZonePatch = Partial<Omit<MaskingZone, 'id'>>

/** The gesture in progress. The geometry it works from stays inside the session. */
export type MaskEditGesture = ZoneEditGesture

export type MaskEditSessionOptions = ZoneEditSessionOptions<MaskingZone>

/**
 * The masking session, as the masking editor's UI reads it: the generic
 * session narrowed to [MaskingZone], plus the master switch under the two
 * names the masking inspector has always called it. It is the generic
 * session — assignable both ways — so the store, the stage and the stream
 * host can hold it without knowing which kind they carry.
 */
export type MaskEditSession = ZoneEditSession<MaskingZone> & {
  /** True while the device's masking master switch is on — the gate a drawn zone paints behind on the stream. */
  maskingEnabled(): boolean
  /** Turns the masking master switch on or off, through the streaming mirror like every streaming control. */
  setMaskingEnabled(on: boolean): void
}

/** The editor for one masking edit session. See createZoneEditSession for the contract. */
export function createMaskEditSession(state: MaskEditState, options: MaskEditSessionOptions = {}): MaskEditSession {
  const session = createZoneEditSession(state, maskingZoneEditKind, options)
  return {
    ...session,
    maskingEnabled: session.masterEnabled,
    setMaskingEnabled: session.setMasterEnabled,
  }
}
