#!/usr/bin/env node
/**
 * Wrapper around the shared L2 reduced-motion gate
 * (`design-system/scripts/gates/check-reduced-motion.mjs`).
 */

import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  stripCssComments,
  checkStylesheet,
  cssFiles,
  runReducedMotionGate,
} from '../../design-system/scripts/gates/check-reduced-motion.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

export { stripCssComments, checkStylesheet, cssFiles };

if (isMainModule(import.meta.url)) {
  const root = path.resolve(fileURLToPath(new URL('..', import.meta.url)));
  runReducedMotionGate({ appRoot: root });
}
