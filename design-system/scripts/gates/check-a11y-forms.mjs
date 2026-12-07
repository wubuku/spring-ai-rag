#!/usr/bin/env node
/**
 * Shared L2 form-accessibility gate for all spring-ai-rag Web GUIs.
 *
 * Enforces six rules across TSX/JSX sources:
 *   1. control-no-name                 form field or <button> with no accessible name
 *   2. orphan-label                    <label> that labels nothing
 *   3. click-non-interactive           click handler unreachable by keyboard
 *   4. weak-allow-reason               exemption comment shorter than 8 chars
 *   5. dialog-title-can-be-empty       <Dialog> whose title can evaluate to ''
 *   6. component-accessible-name-empty custom component accessible-name prop set to ''
 *
 * Usage:
 *   node design-system/scripts/gates/check-a11y-forms.mjs --app <appDir>
 */

import { readFileSync, readdirSync } from 'node:fs';
import { join, relative, resolve, sep } from 'node:path';
import { REPO_ROOT } from '../build-tokens.mjs';
import { stripComments } from './check-design-system.mjs';
import { collectAccessibleNameProps } from './lib/accessible-name-props.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

const SCAN_EXTENSIONS = ['.tsx', '.jsx'];
const SKIP_DIRECTORIES = new Set(['node_modules', 'dist', 'coverage', 'playwright-report', 'test-results']);
const isTestFile = path => /\.(test|spec)\.[cm]?[jt]sx?$/i.test(path);

const CONTROLS = ['input', 'select', 'textarea'];
const NAMEABLE = [...CONTROLS, 'button'];
const NATIVE_INTERACTIVE = new Set(['a', 'button', 'input', 'select', 'textarea', 'summary']);
const INTERACTIVE_ROLES = new Set([
  'button',
  'link',
  'checkbox',
  'radio',
  'switch',
  'tab',
  'menuitem',
  'menuitemcheckbox',
  'menuitemradio',
  'option',
  'slider',
  'spinbutton',
  'textbox',
  'combobox',
]);

const ALLOW_COMMENT = /a11y-allow:\s*(.+?)\s*(?:\*\/)?$/;

const [
  CONTROL_NO_NAME,
  ORPHAN_LABEL,
  CLICK_NON_INTERACTIVE,
  WEAK_ALLOW_REASON,
  DIALOG_EMPTY_TITLE,
  COMPONENT_NAME_EMPTY,
] = Object.freeze([
  'control-no-name',
  'orphan-label',
  'click-non-interactive',
  'weak-allow-reason',
  'dialog-title-can-be-empty',
  'component-accessible-name-empty',
]);

export const VIOLATION_KINDS = Object.freeze([
  CONTROL_NO_NAME,
  ORPHAN_LABEL,
  CLICK_NON_INTERACTIVE,
  WEAK_ALLOW_REASON,
  DIALOG_EMPTY_TITLE,
  COMPONENT_NAME_EMPTY,
]);

function stripHiddenFromAT(html) {
  let out = html;
  for (let guard = 0; guard < 50; guard += 1) {
    const open = /<([A-Za-z][\w.-]*)\b[^>]*?\baria-hidden\s*=\s*(?:"true"|'true'|\{true\})[^>]*>/.exec(out);
    if (!open) return out;
    if (open[0].trimEnd().endsWith('/>')) {
      out = out.slice(0, open.index) + out.slice(open.index + open[0].length);
      continue;
    }
    const tag = open[1];
    const step = new RegExp(`<\\/?${tag}\\b[^>]*>`, 'g');
    step.lastIndex = open.index;
    let depth = 0;
    let closeEnd = -1;
    let token = step.exec(out);
    while (token !== null) {
      if (token[0].startsWith('</')) {
        depth -= 1;
        if (depth === 0) { closeEnd = token.index + token[0].length; break; }
      } else if (!token[0].trimEnd().endsWith('/>')) {
        depth += 1;
      }
      token = step.exec(out);
    }
    if (closeEnd === -1) return out;
    out = out.slice(0, open.index) + out.slice(closeEnd);
  }
  return out;
}

function attr(tagBody, name) {
  const match = tagBody.match(
    new RegExp(`(?:^|[\\s{])${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|\\{([^}]*)\\})`),
  );
  if (!match) return null;
  return { present: true, value: (match[1] ?? match[2] ?? match[3] ?? '').trim() };
}

const hasAttr = (tagBody, name) =>
  new RegExp(`(?:^|[\\s{])${name}(?=[\\s=/>])`).test(tagBody);

function hasButtonName(foundBody, code, foundEnd) {
  if (/\{\.\.\./.test(foundBody)) return true;

  const ariaLabel = attr(foundBody, 'aria-label')?.value ?? '';
  if (ariaLabel.length > 0) return true;
  const title = attr(foundBody, 'title')?.value ?? '';
  if (title.length > 0) return true;
  if (attr(foundBody, 'aria-labelledby')?.value) return true;
  if (/\/>$/.test(foundBody.trim())) return false;

  const inner = code.slice(foundEnd, foundEnd + 4000);
  const close = inner.indexOf('</button>');
  const contents = close === -1 ? inner : inner.slice(0, close);
  if (/\{/.test(contents)) return true;
  const text = stripHiddenFromAT(contents).replace(/<[^>]*>/g, ' ').trim();
  return text.length > 0;
}

function walk(directory) {
  const entries = [];
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (SKIP_DIRECTORIES.has(entry.name)) continue;
      entries.push(...walk(join(directory, entry.name)));
    } else if (SCAN_EXTENSIONS.some(extension => entry.name.endsWith(extension))) {
      entries.push(join(directory, entry.name));
    }
  }
  return entries;
}

function stringSpans(source) {
  const spans = [];
  let index = 0;
  let quote = null;
  let opened = -1;
  while (index < source.length) {
    const char = source[index];
    if (quote !== null) {
      if (char === '\\') {
        index += 2;
        continue;
      }
      if (char === quote) {
        spans.push([opened, index + 1]);
        quote = null;
        opened = -1;
      }
      index += 1;
      continue;
    }
    if (char === '"' || char === "'" || char === '`') {
      quote = char;
      opened = index;
      index += 1;
      continue;
    }
    index += 1;
  }
  if (quote !== null) spans.push([opened, source.length]);
  return spans;
}

const inSpans = (spans, offset) => spans.some(([from, to]) => offset >= from && offset <= to);

function openTags(source, tag, spans = []) {
  const pattern = new RegExp(`<${tag}(?=[\\s/>])`, 'g');
  const found = [];
  let match;
  while ((match = pattern.exec(source)) !== null) {
    const start = match.index;
    if (inSpans(spans, start)) continue;
    let index = start + match[0].length;
    let depth = 0;
    let quote = null;
    for (; index < source.length; index += 1) {
      const char = source[index];
      if (quote !== null) {
        if (char === '\\') {
          index += 1;
        } else if (char === quote) {
          quote = null;
        }
        continue;
      }
      if (char === '"' || char === "'" || char === '`') {
        quote = char;
        continue;
      }
      if (char === '{') {
        depth += 1;
        continue;
      }
      if (char === '}') {
        depth -= 1;
        continue;
      }
      if (char === '>' && depth === 0) break;
    }
    found.push({
      start,
      end: index + 1,
      body: source.slice(start, index + 1),
      line: source.slice(0, start).split('\n').length,
    });
    pattern.lastIndex = index + 1;
  }
  return found;
}

function identifier(raw) {
  if (raw === null) return null;
  const bare = raw.replace(/[{}]/g, '').trim().replace(/^['"`]|['"`]$/g, '').trim();
  return bare.length > 0 ? bare : null;
}

function hiddenFromAT(tagBody) {
  if (hasAttr(tagBody, 'aria-hidden')) {
    const value = attr(tagBody, 'aria-hidden')?.value;
    return value === 'true' || value === '{true}';
  }
  if (/display:\s*['"]?none/.test(tagBody)) return true;
  if (attr(tagBody, 'type')?.value === 'hidden') return true;
  const hidden = attr(tagBody, 'hidden');
  if (hidden) return hidden.value === '' || hidden.value === 'true' || hidden.value === '{true}';
  return false;
}

function wrappedByLabel(source, tagStart) {
  const before = source.slice(0, tagStart);
  const open = before.lastIndexOf('<label');
  if (open === -1) return false;
  if (before.slice(open).match(/^<label[^>]*\/>/)) return false;
  return !before.slice(open).includes('</label>');
}

export function scanFile(path, accessibleNameProps = null, appRoot = process.cwd()) {
  return scanSource(relative(appRoot, path), readFileSync(path, 'utf8'), accessibleNameProps);
}

export function scanSource(relativePath, source, accessibleNameProps = null) {
  if (isTestFile(relativePath)) return [];

  const rawLines = source.split(/\r?\n/);
  const code = stripComments(source);
  const spans = stringSpans(code);
  const violations = [];

  const lineAt = offset => code.slice(0, offset).split('\n').length;
  const allowFor = line => {
    const match = ALLOW_COMMENT.exec(rawLines[line - 1] ?? '') ?? ALLOW_COMMENT.exec(rawLines[line - 2] ?? '');
    return match ? match[1].trim() : null;
  };
  const report = (kind, value, line, allowed = null) =>
    violations.push({ file: relativePath, kind, value, line, allowed });

  const ids = new Set();
  const labelTargets = new Set();
  for (const tag of [
    ...CONTROLS,
    'label',
    'div',
    'span',
    'button',
    'a',
    'section',
    'p',
    'ul',
    'li',
    'h1',
    'h2',
    'h3',
    'h4',
    'form',
    'fieldset',
    'table',
    'tr',
  ]) {
    for (const found of openTags(code, tag, spans)) {
      const id = identifier(attr(found.body, 'id')?.value ?? null);
      if (id) ids.add(id);
    }
  }
  for (const found of openTags(code, 'label', spans)) {
    const target = identifier(attr(found.body, 'htmlFor')?.value ?? null);
    if (target) labelTargets.add(target);
  }

  for (const tag of NAMEABLE) {
    for (const found of openTags(code, tag, spans)) {
      if (hiddenFromAT(found.body)) continue;
      const line = lineAt(found.start);
      const allowed = allowFor(line);

      const ariaLabel = attr(found.body, 'aria-label')?.value ?? '';
      const labelledBy = attr(found.body, 'aria-labelledby')?.value ?? '';
      const title = attr(found.body, 'title')?.value ?? '';
      const id = identifier(attr(found.body, 'id')?.value ?? null);

      if (tag === 'button') {
        if (!hasButtonName(found.body, code, found.end)) {
          report(CONTROL_NO_NAME, tag, line, allowed);
        }
        continue;
      }

      const labelled =
        ariaLabel.length > 0
        || labelledBy.split(/\s+/).filter(Boolean).some(token => ids.has(token))
        || title.length > 0
        || (id !== null && labelTargets.has(id))
        || wrappedByLabel(code, found.start);

      if (!labelled) {
        report(CONTROL_NO_NAME, tag, line, allowed);
      }
    }
  }

  for (const found of openTags(code, 'label', spans)) {
    const line = lineAt(found.start);
    const allowed = allowFor(line);
    if (identifier(attr(found.body, 'htmlFor')?.value ?? null) !== null) continue;
    if (/\/>$/.test(found.body.trim())) continue;
    const inner = code.slice(found.end, found.end + 4000);
    const close = inner.indexOf('</label>');
    const contents = close === -1 ? inner : inner.slice(0, close);
    const wraps = CONTROLS.some(tag => new RegExp(`<${tag}(?=[\\s/>])`).test(contents));
    if (!wraps) {
      report(ORPHAN_LABEL, 'label', line, allowed);
    }
  }

  for (const tag of [...NAMEABLE, 'div', 'span', 'li', 'tr', 'td', 'section', 'p', 'h1', 'h2', 'h3', 'img', 'svg', 'label', 'a']) {
    for (const found of openTags(code, tag, spans)) {
      if (!hasAttr(found.body, 'onClick')) continue;
      if (NATIVE_INTERACTIVE.has(tag)) {
        if (tag !== 'a' || hasAttr(found.body, 'href')) continue;
      }
      const line = lineAt(found.start);
      const allowed = allowFor(line);
      if (attr(found.body, 'aria-hidden')?.value === 'true') continue;

      const role = attr(found.body, 'role')?.value ?? '';
      const focusable = hasAttr(found.body, 'tabIndex') || hasAttr(found.body, 'tabindex');
      const keyboard = hasAttr(found.body, 'onKeyDown') || hasAttr(found.body, 'onKeyUp') || hasAttr(found.body, 'onKeyPress');
      const operable = INTERACTIVE_ROLES.has(role) && focusable && keyboard;

      if (!operable) {
        const missing = [];
        if (!INTERACTIVE_ROLES.has(role)) missing.push('role');
        if (!focusable) missing.push('tabIndex');
        if (!keyboard) missing.push('onKeyDown');
        report(CLICK_NON_INTERACTIVE, `<${tag}> missing ${missing.join('+')}`, line, allowed);
      }
    }
  }

  for (const found of openTags(code, 'Dialog', spans)) {
    const line = lineAt(found.start);
    const title = attr(found.body, 'title');
    if (!title) continue;
    const expression = title.value;
    const literallyEmpty = expression === '' || expression === "''" || expression === '""';
    const coalescesToEmpty = /^\s*\(?\s*[\w$.?\[\]]+\s*\)?\s*\?\?\s*(''|"")\s*$/.test(expression);
    const bareOptionalRead = /^\s*[\w$]+\s*\?\.\s*[\w$]+\s*$/.test(expression);
    if (literallyEmpty) {
      report(DIALOG_EMPTY_TITLE, 'title=""', line, allowFor(line));
    } else if (coalescesToEmpty || bareOptionalRead) {
      report(DIALOG_EMPTY_TITLE, `title={${expression}}`, line, allowFor(line));
    }
  }

  if (accessibleNameProps && accessibleNameProps.size > 0) {
    for (const [component, propNames] of accessibleNameProps) {
      for (const found of openTags(code, component, spans)) {
        const line = lineAt(found.start);
        for (const prop of propNames) {
          const value = attr(found.body, prop);
          if (!value) continue;
          const literallyEmpty = value.value === '' || value.value === "''" || value.value === '""';
          const coalescesToEmpty = /^\s*\(?\s*[\w$.?\[\]]+\s*\)?\s*\?\?\s*(''|"")\s*$/.test(value.value);
          const bareOptionalRead = /^\s*[\w$]+\s*\?\.\s*[\w$]+\s*$/.test(value.value);
          if (literallyEmpty || coalescesToEmpty || bareOptionalRead) {
            report(
              COMPONENT_NAME_EMPTY,
              `<${component} ${prop}=${literallyEmpty ? '""' : `{${value.value}}`}`,
              line,
              allowFor(line),
            );
          }
        }
      }
    }
  }

  for (const [index, raw] of rawLines.entries()) {
    const match = ALLOW_COMMENT.exec(raw);
    if (match && match[1].trim().length < 8) {
      violations.push({
        file: relativePath,
        kind: WEAK_ALLOW_REASON,
        value: raw.trim().slice(0, 60),
        line: index + 1,
        allowed: null,
      });
    }
  }

  return violations;
}

export function fingerprint(violation) {
  return `${violation.file}|${violation.kind}|${violation.value}`;
}

export function runA11yFormsGate({ appRoot }) {
  const sourceRoot = join(appRoot, 'src');
  const paths = walk(sourceRoot);
  const sources = paths.map(path => ({
    relPath: relative(sourceRoot, path).split(sep).join('/'),
    source: readFileSync(path, 'utf8'),
  }));
  const accessibleNameProps = collectAccessibleNameProps(sources);
  const violations = paths.flatMap(path => scanFile(path, accessibleNameProps, appRoot));
  const errors = [];

  for (const violation of violations) {
    if (violation.allowed === null) {
      errors.push(`${violation.file}:${violation.line} [${violation.kind}] ${violation.value}`);
    }
  }

  if (errors.length > 0) {
    console.error(`[${relative(REPO_ROOT, appRoot) || '.'}] Form accessibility violations:`);
    for (const error of errors) console.error(`- ${error}`);
    if (violations.some(v => v.allowed !== null)) {
      console.error(
        '\nFix the violations, or record a justified inline exemption with ' +
          '`/* a11y-allow: <reason> */` on the same or previous line.',
      );
    }
    process.exitCode = 1;
    return;
  }

  console.log(
    `[${relative(REPO_ROOT, appRoot) || '.'}] Form accessibility policy passed; ` +
      `${paths.length} component file(s) scanned, every control named, every label bound, every click target keyboard-operable.`,
  );
}

if (isMainModule(import.meta.url)) {
  const argv = process.argv.slice(2);
  const appIndex = argv.indexOf('--app');
  const appRoot = appIndex !== -1 && argv[appIndex + 1]
    ? resolve(process.cwd(), argv[appIndex + 1])
    : process.cwd();
  runA11yFormsGate({ appRoot });
}
