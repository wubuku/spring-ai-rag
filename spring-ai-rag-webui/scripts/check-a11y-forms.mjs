#!/usr/bin/env node
/**
 * Wrapper around the shared L2 form-accessibility gate
 * (`design-system/scripts/gates/check-a11y-forms.mjs`).
 */

import { fileURLToPath } from 'node:url';
import {
  VIOLATION_KINDS,
  scanFile as sharedScanFile,
  scanSource,
  fingerprint,
  runA11yFormsGate,
} from '../../design-system/scripts/gates/check-a11y-forms.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

const projectRoot = fileURLToPath(new URL('..', import.meta.url));

export function scanFile(path, accessibleNameProps = null) {
  return sharedScanFile(path, accessibleNameProps, projectRoot);
}

export { VIOLATION_KINDS, scanSource, fingerprint };

if (isMainModule(import.meta.url)) {
  runA11yFormsGate({ appRoot: projectRoot });
}
