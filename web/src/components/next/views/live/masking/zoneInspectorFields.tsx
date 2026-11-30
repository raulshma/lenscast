import { createEffect, createSignal, onCleanup } from 'solid-js'
import { Field, TextInput } from '../../../ui'

/**
 * The inspector pieces both zone editors share — privacy masks and motion
 * areas alike: the commit-once-the-hand-settles field, the Enter-to-commit
 * rule, and the fine-tune geometry fields in whole percent. What
 * `ZoneInspector` — the one inspector both kinds use — is built from, beside
 * the per-kind pieces its skins supply.
 */

/** How long after the last keystroke or drag step a typed or dragged field reaches the session. */
export const FIELD_COMMIT_DELAY_MS = 300

// ── Whole percent ───────────────────────────────────────────────────
// Manual entry works in whole percent of the picture, the unit the readout
// and the classic panel's sliders speak. The session keeps the fraction.

export const toPercent = (fraction: number): number => Math.round(fraction * 100)
export const fromPercent = (percent: number): number => percent / 100

/** The four geometry fields, each labelled with its own bounds (the spinners stop there). */
export const GEOMETRY = [
  { key: 'x', min: 0, max: 100 },
  { key: 'y', min: 0, max: 100 },
  { key: 'width', min: 1, max: 100 },
  { key: 'height', min: 1, max: 100 },
] as const

// ── A field that saves once the hand settles ────────────────────────

/**
 * One typed or dragged field of the selected zone. The value on screen is
 * this field's own draft and follows the hand at once; the session — and so
 * the device, at one PUT per `updateZone` — hears it only once the hand goes
 * quiet for FIELD_COMMIT_DELAY_MS, or right away when the field loses the
 * focus. So a word typed is one save, not one per keystroke, and a slider
 * dragged across its range is one save, not one per pixel.
 *
 * A field mid-edit is the operator's: a change arriving from the session
 * (there is none while it has the focus, but the rule is general) waits for
 * the pending commit to land first. When the field goes away — the selection
 * moved, the zone went, the editor closed — whatever is still pending is
 * committed for the zone it was typed into; the session drops it harmlessly
 * if that zone is already gone.
 */
export function lateField<T extends string | number>(read: () => T, write: (value: T) => void) {
  // The draft is typed from the outside. Solid's setter takes its type from
  // the argument and refuses a value that might be a function — which a bare
  // type parameter might — so the signal holds the plain union, and its one
  // setter call goes through a plainly typed function. The value is read
  // back as T once; every write to it was a T to begin with.
  const [held, setHeld] = createSignal<string | number>(read())
  const draft = (): T => held() as T
  const show = (value: string | number): void => {
    setHeld(value)
  }
  let timer: ReturnType<typeof setTimeout> | undefined

  /** The final commit: what is on screen goes to the session now, if anything is waiting. */
  function flush(): void {
    if (timer === undefined) return
    clearTimeout(timer)
    timer = undefined
    write(draft())
  }

  createEffect(() => {
    const committed = read()
    if (timer === undefined) show(committed)
  })
  onCleanup(flush)

  return {
    draft,
    /** The hand moved: show it now, save it when it settles. */
    edit(value: T) {
      show(value)
      if (timer !== undefined) clearTimeout(timer)
      timer = setTimeout(flush, FIELD_COMMIT_DELAY_MS)
    },
    flush,
  }
}

/** Enter in a field commits it: the blur is the commit. */
export function commitOnEnter(e: KeyboardEvent): void {
  if (e.key !== 'Enter') return
  e.preventDefault()
  ;(e.target as HTMLInputElement).blur()
}

// ── One number, in whole percent ────────────────────────────────────

/**
 * A geometry field typed as a whole number of percent. It commits on blur
 * and on Enter — never per keystroke, so a half-typed "1" is not a zone
 * moved to the frame's edge. The field's min/max stop the spinners; a typed
 * number outside them is left to the session, whose frame rule is the one
 * owner of what a legal rectangle is (an origin past the far edge slides
 * back, a width with no room is cut). The field then shows that result, not
 * what was typed; a typed fraction ("12.5") rounds to the whole percent it
 * names. Anything that is not a number puts the zone's value back. A blur
 * without keystrokes commits nothing, and a value the zone already holds
 * reaches the session but saves nothing — the session's own no-op check
 * decides, so an entry that only matches the display's rounding of a finer
 * stored fraction still lands.
 */
export function PercentField(props: {
  label: string
  value: () => number
  min: number
  max: number
  disabled?: boolean
  onCommit: (percent: number) => void
}) {
  const [text, setText] = createSignal(String(props.value()))
  // True from the first keystroke until the commit: meanwhile the field is the operator's, not the zone's.
  let dirty = false

  createEffect(() => {
    const current = props.value()
    if (!dirty) setText(String(current))
  })

  function commit(): void {
    // Whether the entry is news is the session's call, not this comparison's:
    // a stored fraction the whole-percent display rounds (0.315 shows as 32)
    // must stay settable by typing exactly what the field shows, so a field
    // the hand touched always speaks, and the session — the one owner of what
    // changed — saves nothing when the value it already holds matches.
    const typed = dirty
    dirty = false
    // A typed fraction ("12.5") rounds to the whole percent it names — a
    // truncating parse would silently take it for 12.
    const parsed = Math.round(Number.parseFloat(text()))
    if (!Number.isFinite(parsed)) {
      setText(String(props.value()))
      return
    }
    if (typed) props.onCommit(parsed)
    setText(String(props.value()))
  }

  return (
    <Field label={props.label}>
      <TextInput
        disabled={props.disabled}
        class="nx-mask-percent"
        type="number"
        min={props.min}
        max={props.max}
        step={1}
        small
        mono
        value={text()}
        onInput={(value) => {
          dirty = true
          setText(value)
        }}
        onBlur={commit}
        ariaLabel={props.label}
      />
    </Field>
  )
}
