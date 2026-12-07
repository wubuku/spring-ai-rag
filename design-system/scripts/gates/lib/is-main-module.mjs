import { realpathSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

/**
 * True when the module identified by `metaUrl` is the one node was asked to
 * run. Both sides are reduced to real paths first, so a symlink anywhere in
 * the path the caller typed still matches.
 */
export function isMainModule(metaUrl) {
  const entry = process.argv[1];
  if (!entry) return false;
  try {
    return realpathSync(entry) === fileURLToPath(metaUrl);
  } catch {
    return false;
  }
}
