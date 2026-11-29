import { readdirSync } from 'node:fs'
import { join } from 'node:path'

/**
 * The file walk behind the dialect tests (noNativeTitle's JSX scan, the ids
 * source scan): every file under `dir` whose name ends with one of the
 * `extensions`, depth-first in sorted order so an offender list reads the
 * same from run to run. Test files (`*.test.*`) are never yielded — they name
 * the very things the dialect tests police. `node_modules` and dot-directories
 * are skipped so a root that carries them (web/) is walkable.
 */
export function* walkSource(dir: string, extensions: readonly string[]): Generator<string> {
  for (const entry of readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
    const path = join(dir, entry.name)
    if (entry.isDirectory()) {
      if (entry.name === 'node_modules' || entry.name.startsWith('.')) continue
      yield* walkSource(path, extensions)
    } else if (extensions.some((ext) => entry.name.endsWith(ext)) && !entry.name.includes('.test.')) {
      yield path
    }
  }
}
