import type { AuthSessionInfo } from '../api/client'
import { formatExpiry } from './format'
import { t } from './i18n'

/**
 * One session row's text, spelled once for both skins (issue #41): what the
 * session is called and what it may do, when it runs out — the day and the
 * minute, since a session outlives the night it was minted in, or "no expiry"
 * for one signed in while its account's expiry was off — and the address it
 * signed in from, where the device says.
 */
export function sessionLabel(session: AuthSessionInfo): string {
  return [
    t('auth.sessionPrefix', { prefix: session.tokenPrefix }) + (session.role === 'viewer' ? t('auth.viewerRole') : ''),
    session.expiresAtMs == null ? t('auth.noExpiry') : t('auth.expires', { time: formatExpiry(session.expiresAtMs) }),
    session.remoteIp ? t('auth.fromIp', { ip: session.remoteIp }) : '',
  ].filter(Boolean).join(' · ')
}
