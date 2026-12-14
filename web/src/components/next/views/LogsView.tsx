import { For, Show, createEffect, onCleanup, onMount } from 'solid-js'
import { API_DEFAULTS } from '../../../api/defaults'
import type { NextState } from '../NextState'
import { t } from '../../../lib/i18n'
import { hashRouter, isLogsTab, LOGS_DEFAULT_TAB, LOGS_TABS, type LogsTab } from '../../../lib/router'
import type { MlGate } from '../../../lib/motionSuggestion'
import { InspectorSectionContext } from '../ui/SettingItem'
import EventLog from './detection/EventLog'
import SuppressedPanel from './detection/SuppressedPanel'
import AuditPanel from './system/cards/AuditPanel'

const TABPANEL_ID = 'nx-logs-tabpanel'

/**
 * Logs view — the one home for the camera's records (#/logs[/<tab>]): the
 * detection journal, the audit trail, and the episodes the gate kept back,
 * as three tabs over three separate stores, queries, and permissions. The
 * tab is the chapter, mirroring the System view's sub-tabs; an invalid or
 * missing tab normalizes to Detection Events. The audit tab is rendered
 * only for admins — the wire denies the trail to viewers, so the tab is
 * hidden outright rather than shown disabled.
 *
 * Tabs stay mounted while the view is open (hidden, not unmounted), so
 * switching over to check who acked an event and back keeps each list's
 * place; leaving the view unmounts them as every other view's panels do.
 */
export default function LogsView(props: { state: NextState }) {
  const state = props.state
  const router = hashRouter()

  // The filter bars dock under the visible panel's header (layout.css),
  // whose height is not a constant — it wraps taller on narrow screens
  // and differs per panel. Measure the header that is actually on
  // screen and publish it as --nx-logs-header-h on the view root; the
  // hidden tabs' headers report 0 and are skipped. Guarded for
  // environments without ResizeObserver (tests), where the CSS fallback
  // height stands.
  let rootEl: HTMLDivElement | undefined
  let headerObserver: ResizeObserver | undefined
  onMount(() => {
    if (!rootEl || typeof ResizeObserver === 'undefined') return
    const measure = () => {
      for (const header of rootEl!.querySelectorAll<HTMLElement>('.nx-panel-header')) {
        const height = header.getBoundingClientRect().height
        if (height > 0) {
          const next = `${height}px`
          if (rootEl!.style.getPropertyValue('--nx-logs-header-h') !== next) {
            rootEl!.style.setProperty('--nx-logs-header-h', next)
          }
          break
        }
      }
    }
    headerObserver = new ResizeObserver(measure)
    rootEl.querySelectorAll('.nx-panel-header').forEach((header) => headerObserver!.observe(header))
    measure()
  })
  onCleanup(() => headerObserver?.disconnect())

  const showAudit = () => !state.isViewer()

  const tab = (): LogsTab => {
    const current = router.route().tab
    if (current === 'audit' && !showAudit()) return LOGS_DEFAULT_TAB
    return isLogsTab(current) ? current : LOGS_DEFAULT_TAB
  }

  // An out-of-range tab (stale bookmark, hand-typed hash, an audit tab a
  // viewer may not hold) replaces itself with the default so the URL
  // always describes a real, permitted tab.
  createEffect(() => {
    const current = router.route()
    if (current.name !== 'logs') return
    const wanted = current.tab === 'audit' && !showAudit() ? LOGS_DEFAULT_TAB : current.tab
    if (!isLogsTab(wanted) || wanted !== current.tab) {
      router.navigate({ name: 'logs', tab: isLogsTab(wanted) ? wanted : LOGS_DEFAULT_TAB })
    }
  })

  const tabLabel = (name: LogsTab): string => {
    switch (name) {
      case 'audit': return t('audit.title')
      case 'suppressed': return t('security.diag.title')
      default: return t('events.title')
    }
  }

  // The tablist follows the tabs pattern: one Tab stop for the chapter bar,
  // ←/→/Home/End move between chapters and carry focus with the choice.
  // The list is the visible tabs only — a viewer has no audit chapter to
  // land on, so the keys cycle the two they may hold.
  const visibleTabs = (): LogsTab[] => LOGS_TABS.filter((name) => name !== 'audit' || showAudit())
  const onTabKeyDown = (event: KeyboardEvent) => {
    const tabs = visibleTabs()
    const index = tabs.indexOf(tab())
    let next: LogsTab | undefined
    if (event.key === 'ArrowRight') next = tabs[(index + 1) % tabs.length]
    else if (event.key === 'ArrowLeft') next = tabs[(index - 1 + tabs.length) % tabs.length]
    else if (event.key === 'Home') next = tabs[0]
    else if (event.key === 'End') next = tabs[tabs.length - 1]
    if (!next) return
    event.preventDefault()
    router.navigate({ name: 'logs', tab: next })
    setTimeout(() => document.getElementById(`nx-logstab-${next}`)?.focus(), 0)
  }

  // The gate as the device's saved settings leave it — what each recorded
  // suppression is read against in the Suppressed tab.
  const gate = (): MlGate => {
    const stream = state.settings()?.streaming
    return {
      minScorePercent: stream?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent,
      classes: {
        person: stream?.mlIncludePerson ?? API_DEFAULTS.mlIncludePerson,
        pets: stream?.mlIncludePets ?? API_DEFAULTS.mlIncludePets,
        vehicles: stream?.mlIncludeVehicles ?? API_DEFAULTS.mlIncludeVehicles,
      },
    }
  }

  return (
    <div
      class="nx-view nx-logs-view"
      ref={(el) => {
        rootEl = el
      }}
    >
      <div class="nx-view-inner">
        <div class="nx-systabs-wrap">
          <div class="nx-systabs" role="tablist" aria-label={t('view.logs')} onKeyDown={onTabKeyDown}>
            <For each={LOGS_TABS}>
              {(name) => (
                <Show when={name !== 'audit' || showAudit()}>
                  <button
                    type="button"
                    role="tab"
                    id={`nx-logstab-${name}`}
                    class="nx-systab"
                    classList={{ 'nx-systab-active': tab() === name }}
                    aria-selected={tab() === name}
                    aria-controls={TABPANEL_ID}
                    tabindex={tab() === name ? 0 : -1}
                    onClick={() => router.navigate({ name: 'logs', tab: name })}
                  >
                    {tabLabel(name)}
                  </button>
                </Show>
              )}
            </For>
          </div>
          {/* Truncation affordance, as on the System tabs: the row scrolls
              with hidden scrollbars, so a clipped last tab needs an edge cue. */}
          <div class="nx-systabs-fade" aria-hidden="true" />
        </div>

        <div id={TABPANEL_ID} role="tabpanel" aria-labelledby={`nx-logstab-${tab()}`}>
          {/* The panels read their read-only verdict off the inspector
              context, as they do in their other homes (EventLog also takes
              it as a prop, its standalone dial). */}
          <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: state.isViewer }}>
            <div hidden={tab() !== 'events'}>
              <EventLog readOnly={state.isViewer} />
            </div>
            <Show when={showAudit()}>
              <div hidden={tab() !== 'audit'}>
                <AuditPanel />
              </div>
            </Show>
            <div hidden={tab() !== 'suppressed'}>
              <SuppressedPanel gate={gate} />
            </div>
          </InspectorSectionContext.Provider>
        </div>
      </div>
    </div>
  )
}
