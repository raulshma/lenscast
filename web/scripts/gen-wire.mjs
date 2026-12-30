#!/usr/bin/env node
/**
 * Generates src/api/generated/wire.ts from contract/openapi.json — the web
 * console's API types, defaults, clamps and paths, all read off the wire
 * document the device derives from its own DTOs and route table.
 *
 *   npm run gen          rewrite wire.ts (run whenever the document changes)
 *
 * Nothing about the wire is typed by hand here. A property is a named type
 * when the document references a vocabulary schema; it is optional when the
 * device may omit it (`nullable`), when WEB_OPTIONAL lists it, or — for a
 * tolerated field the document requires — when WEB_OPTIONAL lists it anyway
 * (optionality in TS is the dashboard's tolerance, the document's
 * `required` stays the decode truth); it carries the document's own
 * default. WEB_OPTIONAL is the dashboard's one addition: fields that
 * arrived after the oldest device build it still serves, which today's
 * device always answers but an older one omitted.
 */

import { readFileSync, realpathSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const REF = '#/components/schemas/'

/**
 * Fields the dashboard tolerates absent though the device always answers
 * them — each arrived after the oldest device build the dashboard still
 * serves. Keyed by schema, as the document's own `Schema.property` spellings.
 * An entry the document stops carrying (or starts marking nullable) fails
 * generation, so the list cannot outlive the devices it describes.
 */
export const WEB_OPTIONAL = {
  // Additive status/settings fields: the device always answers them today,
  // but a dashboard served to an older build tolerated their absence — the
  // hand types marked exactly these optional for that firmware span.
  AuditEntryDto: ['remoteIp', 'id', 'actorKind', 'role', 'sessionPrefix'],
  AuthConfigDto: ['username', 'password', 'viewerPassword'],
  DetectionEventDto: ['labels', 'clips'],
  // The cursor page's unread count arrived with paging; older builds answer
  // events+total only (nextBeforeId is nullable in the document already).
  DetectionEventsResponseDto: ['unread'],
  MaskingZoneDto: ['color'],
  MotionZoneDto: ['color'],
  RecordingStatusDto: ['isScheduled'],
  // Issue #50's truncation flag: older builds answer sessions+markers
  // without it; the dashboard reads absent as "not truncated".
  RecordingSessionsResponseDto: ['markers', 'markersTruncated'],
  StatusResponseDto: ['encodedVideoBitrate', 'cameraBlockedByLock'],
  StreamingStatusDto: [
    'rtmpEnabled', 'rtmpActive', 'rtmpStatus',
    'whipEnabled', 'whipActive', 'whipStatus',
    'srtEnabled', 'srtActive', 'srtStatus',
    'whepClients',
  ],
  StreamClientsResponseDto: [
    'rtspClients', 'httpClientAddresses',
    'whepCount', 'h264Count', 'hlsCount', 'rtmpCount', 'whipCount', 'srtCount',
  ],
  // The recording-start body the dashboard composes by hand: these DTO
  // fields arrived after the dashboard's start form, which never sends
  // them (the device defaults apply).
  RecordingConfig: ['preRollSeconds', 'trigger', 'usePreRollMuxer'],
}

function literal(value) {
  return JSON.stringify(value)
}

function docComment(text) {
  if (!text) return ''
  return `/** ${String(text).replace(/\*\//g, '*\\/').replace(/\s+/g, ' ').trim()} */\n`
}

/** One line of a `Schema.property`-keyed record, or null when the property carries no clamp. */
function boundsLine(key, prop) {
  const parts = []
  if ('minimum' in prop) parts.push(`min: ${prop.minimum}`)
  if ('maximum' in prop) parts.push(`max: ${prop.maximum}`)
  if ('maxLength' in prop) parts.push(`maxLength: ${prop.maxLength}`)
  if ('maxItems' in prop) parts.push(`maxItems: ${prop.maxItems}`)
  return parts.length ? `  ${literal(key)}: { ${parts.join(', ')} },` : null
}

/** The TypeScript module the document generates, byte for byte. */
export function generate(doc) {
  const schemas = doc.components?.schemas
  if (!schemas) throw new Error('gen-wire: the document carries no components.schemas')
  const fail = (message) => {
    throw new Error(`gen-wire: ${message}`)
  }

  function typeOf(node, where) {
    if (!node) fail(`${where} has no schema`)
    if (node.$ref) {
      const name = String(node.$ref).slice(REF.length)
      if (!(name in schemas)) fail(`${where} references the unknown schema ${name}`)
      return name
    }
    switch (node.type) {
      case 'boolean':
        return 'boolean'
      case 'integer':
      case 'number':
        return 'number'
      case 'string':
        return 'string'
      case 'array':
        return `${typeOf(node.items, `${where}[]`)}[]`
      case 'object':
        if (node.additionalProperties) {
          return `Record<string, ${typeOf(node.additionalProperties, `${where}{}`)}>`
        }
        return fail(`${where} is an inline object the document does not describe`)
      default:
        return fail(`${where} has no type`)
    }
  }

  const vocabulary = []
  const types = []
  const wire = []
  const bounds = []

  for (const [name, schema] of Object.entries(schemas)) {
    if (Array.isArray(schema.enum)) {
      vocabulary.push(`  ${name}: [${schema.enum.map(literal).join(', ')}],`)
      types.push(
        `${docComment(schema.description)}export type ${name} = (typeof VOCABULARY)[${literal(name)}][number]`,
      )
      continue
    }
    if (schema.type !== 'object') fail(`${name} is neither an object nor a vocabulary`)
    const properties = schema.properties ?? {}
    const required = new Set(schema.required ?? [])
    for (const key of required) {
      if (!(key in properties)) fail(`${name} requires ${key}, which it does not document`)
    }
    const tolerated = WEB_OPTIONAL[name] ?? []
    for (const key of tolerated) {
      if (!(key in properties)) fail(`WEB_OPTIONAL lists ${name}.${key}, which the document no longer carries`)
      if (properties[key].nullable === true) {
        fail(`WEB_OPTIONAL lists ${name}.${key}, which the document already marks nullable`)
      }
    }
    const members = []
    for (const [key, prop] of Object.entries(properties)) {
      const where = `${name}.${key}`
      const nullable = prop.nullable === true
      const optional = tolerated.includes(key) || (!required.has(key) && nullable)
      members.push(
        `${docComment(prop.description)}  ${key}${optional ? '?' : ''}: ${typeOf(prop, where)}${nullable ? ' | null' : ''}`,
      )
      if ('default' in prop) wire.push(`  ${literal(where)}: ${literal(prop.default)},`)
      const bound = boundsLine(where, prop)
      if (bound) bounds.push(bound)
    }
    types.push(`${docComment(schema.description)}export interface ${name} {\n${members.join('\n')}\n}`)
  }

  for (const name of Object.keys(WEB_OPTIONAL)) {
    if (!(name in schemas)) fail(`WEB_OPTIONAL lists the schema ${name}, which the document no longer carries`)
  }

  const paths = [...new Set(Object.keys(doc.paths ?? {}))]

  return [
    '// GENERATED by `npm run gen` from web/contract/openapi.json — do not edit.',
    '// That document is what the device derives from its own wire samples and',
    '// route table; a change to either that skips regeneration fails the tests',
    '// on both sides. The property comments are the document\'s own prose.',
    '',
    '// ── vocabularies: the closed sets the device publishes ──',
    '/** Every vocabulary the document names; each value\'s type is its own entry below. */',
    'export const VOCABULARY = {',
    ...vocabulary,
    '} as const',
    '',
    '// ── the wire types, one interface per schema ──',
    ...types.flatMap((type) => [type, '']),
    '// ── defaults, clamps and paths, keyed `Schema.property` ──',
    '/** Every documented default: the value a fresh device answers, and the one a decoder fills. */',
    'export const WIRE = {',
    ...wire,
    '} as const',
    '',
    '/** Every documented clamp — a numeric span, a text length or a list size. */',
    'export const WIRE_BOUNDS = {',
    ...bounds,
    '} as const',
    '',
    '/** Every path the device answers, in route-table order; a trailing `/` names a prefix route. */',
    `export const PATHS = [${paths.map((path) => `\n  ${literal(path)},`).join('')}\n] as const`,
    '',
  ].join('\n')
}

function main() {
  const here = dirname(fileURLToPath(import.meta.url))
  const document = resolve(here, '../contract/openapi.json')
  const target = resolve(here, '../src/api/generated/wire.ts')
  const text = generate(JSON.parse(readFileSync(document, 'utf8')))
  writeFileSync(target, text)
  process.stdout.write(`gen-wire: wrote ${target.slice(target.lastIndexOf('web/') )} from contract/openapi.json\n`)
}

if (process.argv[1] && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main()
}
