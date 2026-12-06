import { createContext, useContext, Show, type Accessor, type JSX } from 'solid-js'

export interface InspectorSectionContextValue {
  hiddenItems: Accessor<readonly string[]>
  readOnly: Accessor<boolean>
  title?: Accessor<string>
  headerActions?: JSX.Element
  allHidden?: Accessor<boolean>
  emptyState?: JSX.Element
}

export const InspectorSectionContext = createContext<InspectorSectionContextValue>()

export function useInspectorSection(): InspectorSectionContextValue | undefined {
  return useContext(InspectorSectionContext)
}

/**
 * One row of a configurable section. In the inspector a placement can hide
 * it by id; in a rack (no provider) it always shows.
 *
 * Both paths go through the [Show]. A bare `return props.children` looks
 * like the cheap equivalent outside the inspector, but Solid runs every
 * component body untracked (`createComponent`), so that read evaluates the
 * children exactly once with no subscriber — and a conditional written
 * directly under a SettingItem froze on its mount-time branch while the
 * components nested deeper inside kept reacting (issue #32: the recording
 * verb never flipped to Stop in the capture rack).
 */
export function SettingItem(props: { id: string; children: JSX.Element }) {
  const context = useInspectorSection()
  return (
    <Show when={!context || !context.hiddenItems().includes(props.id)} fallback={null}>
      {props.children}
    </Show>
  )
}
