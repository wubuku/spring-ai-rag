#!/usr/bin/env node
/**
 * Shared L2 reduced-motion gate for all spring-ai-rag Web GUIs.
 *
 * Any rule that declares an `infinite` animation must have its selector
 * neutralized (`animation: none` or `animation-name: none`) inside a
 * `@media (prefers-reduced-motion: reduce)` block.
 *
 * Usage:
 *   node design-system/scripts/gates/check-reduced-motion.mjs --app <appDir>
 */

import path from 'node:path';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { REPO_ROOT } from '../build-tokens.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

const INFINITE = /\binfinite\b/;
const REDUCED = /@media[^{]*prefers-reduced-motion\s*:\s*reduce/;
const ANIMATION_DECL = /(?:^|[;{\s])(animation|animation-name)\s*:\s*([^;}]*)/g;

export function stripCssComments(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
}

function blocks(src) {
  const out = [];
  const stack = [];
  let preludeStart = 0;
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    if (c === '{') {
      const start = i;
      stack.push({
        prelude: src.slice(preludeStart, i).trim(),
        bodyStart: i + 1,
        startLine: src.slice(0, start).split('\n').length,
      });
      preludeStart = i + 1;
      i++;
    } else if (c === '}') {
      const block = stack.pop();
      if (block) {
        out.push({
          prelude: block.prelude,
          body: src.slice(block.bodyStart, i),
          bodyStart: block.bodyStart,
          startLine: block.startLine,
          parents: stack.map((f) => f.prelude),
        });
      }
      preludeStart = i + 1;
      i++;
    } else {
      if (c === ';' && stack.length === 0) preludeStart = i + 1;
      i++;
    }
  }
  return out;
}

function selectorList(prelude) {
  return prelude
    .split(',')
    .map((s) => s.replace(/\s+/g, ' ').trim())
    .filter(Boolean);
}

function animationsIn(body) {
  const found = [];
  ANIMATION_DECL.lastIndex = 0;
  let m;
  while ((m = ANIMATION_DECL.exec(body)) !== null) {
    found.push({
      value: m[2].replace(/\s+/g, ' ').trim(),
      line: body.slice(0, m.index).split('\n').length,
    });
  }
  return found;
}

export function checkStylesheet(name, css) {
  const src = stripCssComments(css);
  const all = blocks(src);
  const reduced = (block) => block.parents.some((p) => REDUCED.test(p));

  const neutralized = new Set();
  for (const block of all) {
    if (!reduced(block)) continue;
    const animations = animationsIn(block.body);
    if (!animations.some((a) => /^\s*none\s*$/.test(a.value))) continue;
    for (const selector of selectorList(block.prelude)) neutralized.add(selector);
  }

  const findings = [];
  for (const block of all) {
    if (reduced(block)) continue;
    if (block.prelude.startsWith('@')) continue;
    const animations = animationsIn(block.body);
    for (const animation of animations) {
      if (!INFINITE.test(animation.value)) continue;
      for (const selector of selectorList(block.prelude)) {
        if (neutralized.has(selector)) continue;
        findings.push({
          selector,
          value: animation.value,
          file: name,
          line: animation.line + block.startLine - 1,
        });
      }
    }
  }
  return findings;
}

export function cssFiles(dir) {
  const out = [];
  for (const entry of readdirSync(dir).sort()) {
    const full = path.join(dir, entry);
    if (statSync(full).isDirectory()) out.push(...cssFiles(full));
    else if (entry.endsWith('.css')) out.push(full);
  }
  return out;
}

export function runReducedMotionGate({ appRoot }) {
  const srcDir = path.join(appRoot, 'src');
  const files = cssFiles(srcDir);

  const findings = files.flatMap((file) => {
    const rel = path.relative(srcDir, file);
    return checkStylesheet(rel, readFileSync(file, 'utf8'));
  });

  const label = path.relative(REPO_ROOT, appRoot) || '.';
  console.log(`[${label}] CSS files scanned: ${files.length}.`);
  if (findings.length === 0) {
    console.log(`[${label}] Every animation that runs forever is neutralized under prefers-reduced-motion.`);
    return;
  }

  console.error(`\n[${label}] ${findings.length} animation(s) that never stop and cannot be turned off:\n`);
  for (const f of findings) {
    console.error(`  ${f.file}:${f.line}  ${f.selector}  ${f.value}`);
  }
  console.error('\nAdd the guard:');
  console.error("  @media (prefers-reduced-motion: reduce) {\n    <selector> { animation: none; }\n  }");
  process.exitCode = 1;
}

if (isMainModule(import.meta.url)) {
  const argv = process.argv.slice(2);
  const appIndex = argv.indexOf('--app');
  const appRoot = appIndex !== -1 && argv[appIndex + 1]
    ? path.resolve(process.cwd(), argv[appIndex + 1])
    : process.cwd();
  runReducedMotionGate({ appRoot });
}
