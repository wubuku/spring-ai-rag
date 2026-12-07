#!/usr/bin/env node
/**
 * Wrapper around the shared L1 token generator (`design-system/scripts/build-tokens.mjs`).
 *
 * Preserves the exact module API expected by `spring-ai-rag-webui` scripts and tests
 * while keeping `design-system/tokens/tokens.json` as the single canonical source.
 */

import {
  SOURCE_PATH,
  WEBUI_CSS_OUTPUT_PATH as CSS_OUTPUT_PATH,
  WEBUI_TS_OUTPUT_PATH as TS_OUTPUT_PATH,
  WEBUI_WIDGET_OUTPUT_PATH as WIDGET_OUTPUT_PATH,
  OPERATOR_CSS_OUTPUT_PATH,
  parseSource,
  renderCss,
  renderOperatorCss,
  renderTs,
  renderWidgetTokensCss,
  syncWidgetTokens,
  buildOutputs,
  runCli,
} from '../../design-system/scripts/build-tokens.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

export {
  SOURCE_PATH,
  CSS_OUTPUT_PATH,
  TS_OUTPUT_PATH,
  WIDGET_OUTPUT_PATH,
  OPERATOR_CSS_OUTPUT_PATH,
  parseSource,
  renderCss,
  renderOperatorCss,
  renderTs,
  renderWidgetTokensCss,
  syncWidgetTokens,
  buildOutputs,
};

if (isMainModule(import.meta.url)) {
  try {
    runCli();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
