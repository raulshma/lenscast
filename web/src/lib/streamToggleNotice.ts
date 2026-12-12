import { createSignal } from 'solid-js'
import type { DeviceStatus } from '../types'

/**
 * A stream toggle made by key (issue #41), in its three steps — the ask,
 * the confirmation and the answer on screen. A key has no button to change
 * under the hand, so the answer is said out loud: App remembers what the
 * keypress asked for, waits for the device's status to confirm it, and puts
 * the news in the module-level store here (the pipStore and motionOverlayStore
 * pattern); StreamToggleNotice draws it in two places — at the app's edge,
 * and inside the preview container, the only thing visible in full screen.
 */
export type ToggleLane = 'web' | 'rtsp' | 'rtmp'

/**
 * The six flags the lanes read — and nothing else on the status. The device's
 * whole streaming block satisfies it; a test passes the six alone.
 */
export type LaneFlags = Pick<
  DeviceStatus['streaming'],
  'webStreamingEnabled' | 'webStreamingActive' | 'rtspEnabled' | 'rtspStreamingActive' | 'rtmpEnabled' | 'rtmpActive'
>

/**
 * The lanes a key can toggle, and where each one's two states live on the
 * status: `active` is what the device confirms, `armed` what it is set up
 * to do. Read exactly as the Start/Stop buttons read them.
 */
export const TOGGLE_LANES: Readonly<Record<ToggleLane, { active: (s: LaneFlags) => boolean; armed: (s: LaneFlags) => boolean }>> = {
  web: { active: (s) => s.webStreamingActive === true, armed: (s) => s.webStreamingEnabled === true },
  rtsp: { active: (s) => s.rtspStreamingActive === true, armed: (s) => s.rtspEnabled === true },
  rtmp: { active: (s) => s.rtmpActive === true, armed: (s) => s.rtmpEnabled === true },
}

export type ToggleVerdict = 'start' | 'stop' | 'none'

/**
 * What a keypress on `lane` asks for, from the device's last status: a live
 * lane stops, an armed one starts, and a lane that is neither ignores the
 * key — there is nothing to start and the Start buttons are disabled too.
 */
export function toggleVerdict(lane: ToggleLane, flags: LaneFlags | undefined): ToggleVerdict {
  if (!flags) return 'none'
  const states = TOGGLE_LANES[lane]
  if (states.active(flags)) return 'stop'
  return states.armed(flags) ? 'start' : 'none'
}

/** What a keypress is waiting to hear confirmed: the lane, and the state it was in when pressed. */
export interface ToggleWait {
  lane: ToggleLane
  before: boolean
}

/**
 * True once the status confirms the toggle — the lane's state has moved off
 * the one the keypress remembered. A status that merely repeats it is not an
 * answer (the polls between the keypress and the device's change all do).
 */
export function toggleConfirmed(wait: ToggleWait, flags: LaneFlags | undefined): boolean {
  return !!flags && TOGGLE_LANES[wait.lane].active(flags) !== wait.before
}

export interface StreamToggleNotice {
  lane: ToggleLane
  /** The device's confirmed state after the toggle. */
  on: boolean
}

/** How long the answer stays up. */
export const STREAM_TOGGLE_NOTICE_MS = 2500

/**
 * How long a key's toggle waits for the device to confirm it. A status that
 * never differs from the one the keypress remembered is never answered, and
 * the wait forgets itself — so it cannot answer for a later change.
 */
export const TOGGLE_WAIT_MS = 6000

const [notice, setNotice] = createSignal<StreamToggleNotice | null>(null)
let timer: ReturnType<typeof setTimeout> | null = null

export function streamToggleNotice(): StreamToggleNotice | null {
  return notice()
}

export function announceStreamToggle(lane: ToggleLane, on: boolean): void {
  // A new object every time: the same verdict twice in a row is still news.
  setNotice({ lane, on })
  if (timer) clearTimeout(timer)
  timer = setTimeout(() => setNotice(null), STREAM_TOGGLE_NOTICE_MS)
}

/** Reset the module singleton between tests. */
export function resetStreamToggleNoticeForTests(): void {
  if (timer) clearTimeout(timer)
  timer = null
  setNotice(null)
}
