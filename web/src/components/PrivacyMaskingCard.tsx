import { Show, For, createSignal } from 'solid-js'
import SettingsCard from './SettingsCard'
import type { MaskingType, MaskingZone, StreamingSettings } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { t } from '../lib/i18n'
import { polygonBBox, withZoneBbox, zonePolygonsOf } from '../lib/maskingZonePolicy'
import { maskingZoneEditKind } from '../lib/zoneEditKind'
import { MASK_KEYS } from '../lib/labelKeys'

interface Props {
  streaming: () => StreamingSettings
  onUpdate: (patch: Partial<StreamingSettings>) => void
}

export default function PrivacyMaskingCard(props: Props) {
  const s = () => props.streaming()
  const zones = () => s().maskingZones ?? []
  const [expandedZoneId, setExpandedZoneId] = createSignal<string | null>(null)

  function addZone() {
    const newZone = maskingZoneEditKind.createZone({ x: 0.1, y: 0.1, width: 0.3, height: 0.3 }, zones())
    props.onUpdate({ maskingZones: [...zones(), newZone] })
    setExpandedZoneId(newZone.id)
  }
  function removeZone(id: string) {
    props.onUpdate({ maskingZones: zones().filter((z) => z.id !== id) })
    if (expandedZoneId() === id) setExpandedZoneId(null)
  }

  function updateZone(id: string, patch: Partial<MaskingZone>) {
    props.onUpdate({
      maskingZones: zones().map((z) => {
        if (z.id !== id) return z
        // Geometry patches (the percent sliders) re-fit the first
        // sub-region's bounds — writing the legacy rectangle fields alone
        // would be overridden by the rings the server prefers.
        const { x, y, width, height, ...rest } = patch
        const merged = { ...z, ...rest }
        if (x === undefined && y === undefined && width === undefined && height === undefined) return merged
        const first = zonePolygonsOf(z)[0]
        const base = (first && polygonBBox(first.points)) || z
        return withZoneBbox(merged, {
          x: x ?? base.x,
          y: y ?? base.y,
          width: width ?? base.width,
          height: height ?? base.height,
        })
      }),
    })
  }

  function toggleZoneExpanded(id: string) {
    setExpandedZoneId((prev) => (prev === id ? null : id))
  }

  return (
    <SettingsCard
      icon={
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <rect x="3" y="3" width="7" height="7" fill="currentColor" opacity="0.3" />
          <rect x="14" y="14" width="7" height="7" fill="currentColor" opacity="0.3" />
          <rect x="3" y="14" width="7" height="7" />
          <rect x="14" y="3" width="7" height="7" />
        </svg>
      }
      title={t('privacy.title')}
    >
      <div class="settings-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('privacy.enable')}</span>
          <label class="toggle-switch" for="masking-enabled-toggle">
            <input
              id="masking-enabled-toggle"
              type="checkbox"
              checked={s().maskingEnabled}
              onChange={(e) => props.onUpdate({ maskingEnabled: e.currentTarget.checked })}
            />
            <span class="toggle-slider" />
          </label>
        </div>
      </div>

      <Show when={s().maskingEnabled}>
        <div class="settings-group">
          <div class="setting-row" style={{ 'justify-content': 'space-between', 'align-items': 'center' }}>
            <span class="setting-label">{t('privacy.zones', { count: zones().length })}</span>
            <button
              class="card-btn card-btn-primary"
              style={{ 'font-size': '12px', padding: '4px 10px' }}
              onClick={addZone}
            >
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5">
                <line x1="12" y1="5" x2="12" y2="19" />
                <line x1="5" y1="12" x2="19" y2="12" />
              </svg>
              {t('privacy.addZone')}
            </button>
          </div>
        </div>

        <For each={zones()}>
          {(zone) => (
            <div class="settings-group" style={{ 'margin-top': '4px' }}>
              {/* The row itself takes no click: its disclosure is a real
                  button (Enter/Space natively, like the next panel's), and
                  the × beside it is that button's sibling — a press on
                  either is its own, and never toggles the other. */}
              <div
                class="setting-row"
                style={{ 'flex-wrap': 'wrap', gap: '4px' }}
              >
                <button
                  type="button"
                  aria-expanded={expandedZoneId() === zone.id}
                  onClick={() => toggleZoneExpanded(zone.id)}
                  style={{
                    display: 'flex',
                    'align-items': 'center',
                    gap: '8px',
                    flex: 1,
                    cursor: 'pointer',
                    background: 'transparent',
                    border: 'none',
                    padding: '0',
                    font: 'inherit',
                    color: 'inherit',
                    'text-align': 'left',
                  }}
                >
                  <svg
                    width="16"
                    height="16"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                    aria-hidden="true"
                    style={{
                      transform: expandedZoneId() === zone.id ? 'rotate(90deg)' : 'none',
                      transition: 'transform 0.15s',
                    }}
                  >
                    <polyline points="9 18 15 12 9 6" />
                  </svg>
                  <span class="setting-label" style={{ flex: 1 }}>
                    {zone.label || t('privacy.zone', { n: zones().indexOf(zone) + 1 })}
                  </span>
                  <span
                    style={{
                      'font-size': '11px',
                      padding: '2px 6px',
                      'border-radius': '4px',
                      background: zone.type === 'BLACKOUT' ? '#374151' : zone.type === 'PIXELATE' ? '#1e3a5f' : '#3b1f5e',
                      color: '#9ca3af',
                    }}
                  >
                    {t(MASK_KEYS[zone.type])}
                  </span>
                </button>
                <button
                  class="card-btn"
                  style={{
                    'font-size': '16px',
                    padding: '2px 6px',
                    color: '#ef4444',
                    background: 'transparent',
                    border: 'none',
                    cursor: 'pointer',
                    'line-height': 1,
                  }}
                  onClick={(e) => {
                    e.stopPropagation()
                    removeZone(zone.id)
                  }}
                  title={t('privacy.removeZone')}
                >
                  ×
                </button>
              </div>

              <Show when={expandedZoneId() === zone.id}>
                <div style={{ 'margin-top': '8px', 'padding-left': '24px' }}>
                  <label class="setting-row">
                    <span class="setting-label">{t('privacy.label')}</span>
                    <input
                      type="text"
                      class="text-input text-input-sm"
                      value={zone.label}
                      placeholder={t('privacy.labelPlaceholder')}
                      onChange={(e) => updateZone(zone.id, { label: e.currentTarget.value })}
                    />
                  </label>

                  <div class="field-row field-row-toggle">
                    <span class="field-label">{t('privacy.enabled')}</span>
                    <label class="toggle-switch" for={`mask-zone-enabled-${zone.id}`}>
                      <input
                        id={`mask-zone-enabled-${zone.id}`}
                        type="checkbox"
                        checked={zone.enabled}
                        onChange={(e) => updateZone(zone.id, { enabled: e.currentTarget.checked })}
                      />
                      <span class="toggle-slider" />
                    </label>
                  </div>

                  <div class="setting-row">
                    <span class="setting-label">{t('privacy.maskType')}</span>
                    <select
                      class="select-input select-input-sm"
                      value={zone.type}
                      onChange={(e) => updateZone(zone.id, { type: e.currentTarget.value as MaskingType })}
                    >
                      {Object.keys(MASK_KEYS).map((value) => (
                        <option value={value}>{t(MASK_KEYS[value as MaskingType])}</option>
                      ))}
                    </select>
                  </div>

                  <div class="setting-row">
                    <span class="setting-label">{t('privacy.x')}</span>
                    <input
                      type="range"
                      class="range-input"
                      min="0"
                      max="100"
                      value={Math.round(zone.x * 100)}
                      onInput={(e) => updateZone(zone.id, { x: parseInt(e.currentTarget.value) / 100 })}
                    />
                    <span class="range-value">{Math.round(zone.x * 100)}%</span>
                  </div>

                  <div class="setting-row">
                      <span class="setting-label">{t('privacy.y')}</span>
                    <input
                      type="range"
                      class="range-input"
                      min="0"
                      max="100"
                      value={Math.round(zone.y * 100)}
                      onInput={(e) => updateZone(zone.id, { y: parseInt(e.currentTarget.value) / 100 })}
                    />
                    <span class="range-value">{Math.round(zone.y * 100)}%</span>
                  </div>

                  <div class="setting-row">
                      <span class="setting-label">{t('privacy.width')}</span>
                    <input
                      type="range"
                      class="range-input"
                      min="1"
                      max="100"
                      value={Math.round(zone.width * 100)}
                      onInput={(e) => updateZone(zone.id, { width: parseInt(e.currentTarget.value) / 100 })}
                    />
                    <span class="range-value">{Math.round(zone.width * 100)}%</span>
                  </div>

                  <div class="setting-row">
                      <span class="setting-label">{t('privacy.height')}</span>
                    <input
                      type="range"
                      class="range-input"
                      min="1"
                      max="100"
                      value={Math.round(zone.height * 100)}
                      onInput={(e) => updateZone(zone.id, { height: parseInt(e.currentTarget.value) / 100 })}
                    />
                    <span class="range-value">{Math.round(zone.height * 100)}%</span>
                  </div>

                  <Show when={zone.type === 'PIXELATE'}>
                    <div class="setting-row">
                      <span class="setting-label">{t('privacy.pixelSize')}</span>
                      <input
                        type="range"
                        class="range-input"
                        min={API_DEFAULTS.maskingPixelateSizeMin}
                        max={API_DEFAULTS.maskingPixelateSizeMax}
                        value={zone.pixelateSize}
                        onInput={(e) => updateZone(zone.id, { pixelateSize: parseInt(e.currentTarget.value) })}
                      />
                      <span class="range-value">{zone.pixelateSize}px</span>
                    </div>
                  </Show>

                  <Show when={zone.type === 'BLUR'}>
                    <div class="setting-row">
                      <span class="setting-label">{t('privacy.blurRadius')}</span>
                      <input
                        type="range"
                        class="range-input"
                        min={API_DEFAULTS.maskingBlurRadiusMin}
                        max={API_DEFAULTS.maskingBlurRadiusMax}
                        value={Math.round(zone.blurRadius)}
                        onInput={(e) => updateZone(zone.id, { blurRadius: parseFloat(e.currentTarget.value) })}
                      />
                      <span class="range-value">{Math.round(zone.blurRadius)}</span>
                    </div>
                  </Show>
                </div>
              </Show>
            </div>
          )}
        </For>

        <Show when={zones().length === 0}>
          <div style={{ 'text-align': 'center', padding: '16px 0', color: '#6b7280', 'font-size': '13px' }}>
            {t('privacy.empty')}
          </div>
        </Show>
      </Show>
    </SettingsCard>
  )
}
