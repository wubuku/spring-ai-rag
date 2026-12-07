#!/usr/bin/env node
/**
 * Wrapper around the shared L2 design-system gate
 * (`design-system/scripts/gates/check-design-system.mjs`).
 */

import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  stripComments,
  scanFile as sharedScanFile,
  scanSource,
  fingerprint,
  countUnresolved,
  compareToBaseline,
  readBaseline as sharedReadBaseline,
  runDesignSystemGate,
} from '../../design-system/scripts/gates/check-design-system.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

const projectRoot = fileURLToPath(new URL('..', import.meta.url));
const defaultBaselinePath = join(projectRoot, 'design-tokens/design-debt-baseline.json');

export function scanFile(path, context) {
  return sharedScanFile(path, { appRoot: projectRoot, ...context });
}

export function readBaseline(path = defaultBaselinePath) {
  return sharedReadBaseline(path, projectRoot);
}

export {
  stripComments,
  scanSource,
  fingerprint,
  countUnresolved,
  compareToBaseline,
};

if (isMainModule(import.meta.url)) {
  runDesignSystemGate({
    appRoot: projectRoot,
    baselinePath: defaultBaselinePath,
    legacyBaselinePath: join(projectRoot, 'scripts/design-token-color-baseline.json'),
    writeBaseline: process.argv.includes('--write-baseline'),
  });
}
