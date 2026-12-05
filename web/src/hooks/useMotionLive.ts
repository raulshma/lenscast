import { createEffect, createSignal, onCleanup, type Accessor } from 'solid-js'
import { getMotionLive } from '../api/client'
import type { MotionLive } from '../types'

/**
 * How often the stage asks for the detector's latest sample: five a second,
 * the rate the read is built for — a sample the detector already keeps, with
 * no work on its frame path. Faster than the eye needs to follow the cells
 * from one frame to the next; slow enough to be nothing on the wire.
 */
export const MOTION_LIVE_POLL_MS = 200

export interface MotionLivePoll {
  /** The latest sample: null until one lands, and from the moment the poll stops or a read fails. */
  sample: Accessor<MotionLive | null>
  /** True once a read has failed, until one lands again. */
  failing: Accessor<boolean>
}

/**
 * One fixed-rate poll of the detector's sample, for as long as [active] is
 * true — and no longer: an overlay that is turned off, or a stage that is
 * not the one on screen, asks nothing. A tick never stacks on a read still
 * in flight (a slow answer is waited for, not raced), and a hidden tab skips
 * its ticks like every other poll here.
 *
 * A read that fails clears the sample: the overlay shows that it could not
 * read the detector rather than the last thing it happened to see.
 */
export function createMotionLivePoll(active: () => boolean, intervalMs: number = MOTION_LIVE_POLL_MS): MotionLivePoll {
  const [sample, setSample] = createSignal<MotionLive | null>(null)
  const [failing, setFailing] = createSignal(false)

  createEffect(() => {
    if (!active()) return
    let running = true
    let inFlight = false
    const refresh = async (): Promise<void> => {
      if (!running || inFlight || document.hidden) return
      inFlight = true
      try {
        const next = await getMotionLive()
        if (!running) return
        setSample(next)
        setFailing(false)
      } catch {
        if (!running) return
        setSample(null)
        setFailing(true)
      } finally {
        inFlight = false
      }
    }
    void refresh()
    const timer = setInterval(() => void refresh(), intervalMs)
    onCleanup(() => {
      running = false
      clearInterval(timer)
      setSample(null)
      setFailing(false)
    })
  })

  return { sample, failing }
}
