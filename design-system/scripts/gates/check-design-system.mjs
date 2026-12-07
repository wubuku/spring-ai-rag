#!/usr/bin/env node
/**
 * Shared L2 design-system gate for all spring-ai-rag Web GUIs.
 *
 * Framework-agnostic static scanner covering CSS, TS, TSX and SVG:
 *
 *   1. undefined-variable     var(--x) with no definition
 *   2. numeric-z-index        literal stacking order instead of --z-* tokens
 *   3. raw-color              hex/rgb/hsl/named colour outside the token source
 *   4. transition-all         `transition: all` (must enumerate properties)
 *   5. letter-spacing         non-zero tracking
 *   6. important              `!important` without a stated reason
 *   7. cross-page-import      one page importing another page's CSS module
 *   8. legacy-alias           call sites of compatibility aliases
 *   9. emoji-glyph            emoji or dingbats used as interface icons
 *  10. css-syntax             a stylesheet that does not parse
 *  11. weak-allow-reason      an exemption comment shorter than 8 characters
 *
 * Usage:
 *   node design-system/scripts/gates/check-design-system.mjs --app <appDir>
 *     [--baseline <relPath>] [--generated <relPath>] [--write-baseline]
 */

import { readFileSync, writeFileSync, readdirSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildOutputs, REPO_ROOT, SOURCE_PATH } from '../build-tokens.mjs';
import { isMainModule } from './lib/is-main-module.mjs';

const SCAN_EXTENSIONS = ['.css', '.ts', '.tsx', '.svg'];
const SKIP_DIRECTORIES = new Set(['node_modules', 'dist', 'coverage', 'playwright-report', 'test-results']);
const isTestFile = path => /\.(test|spec)\.[cm]?[jt]sx?$/i.test(path);

const DEFAULT_GENERATED_SOURCES = new Set([
  'src/styles/tokens.css',
  'src/styles/tokens.generated.css',
]);

const STRUCTURAL_KEYWORDS = new Set([
  'transparent',
  'currentcolor',
  'none',
  'inherit',
  'initial',
  'unset',
  'revert',
  'revert-layer',
]);

const NAMED_COLORS = new Set(
  (
    'aliceblue antiquewhite aqua aquamarine azure beige bisque black blanchedalmond blue ' +
    'blueviolet brown burlywood cadetblue chartreuse chocolate coral cornflowerblue cornsilk ' +
    'crimson cyan darkblue darkcyan darkgoldenrod darkgray darkgreen darkgrey darkkhaki ' +
    'darkmagenta darkolivegreen darkorange darkorchid darkred darksalmon darkseagreen ' +
    'darkslateblue darkslategray darkslategrey darkturquoise darkviolet deeppink deepskyblue ' +
    'dimgray dimgrey dodgerblue firebrick floralwhite forestgreen fuchsia gainsboro ghostwhite ' +
    'gold goldenrod gray green greenyellow grey honeydew hotpink indianred indigo ivory khaki ' +
    'lavender lavenderblush lawngreen lemonchiffon lightblue lightcoral lightcyan ' +
    'lightgoldenrodyellow lightgray lightgreen lightgrey lightpink lightsalmon lightseagreen ' +
    'lightskyblue lightslategray lightslategrey lightsteelblue lightyellow lime limegreen ' +
    'linen magenta maroon mediumaquamarine mediumblue mediumorchid mediumpurple ' +
    'mediumseagreen mediumslateblue mediumspringgreen mediumturquoise mediumvioletred ' +
    'midnightblue mintcream mistyrose moccasin navajowhite navy oldlace olive olivedrab ' +
    'orange orangered orchid palegoldenrod palegreen paleturquoise palevioletred papayawhip ' +
    'peachpuff peru pink plum powderblue purple rebeccapurple red rosybrown royalblue ' +
    'saddlebrown salmon sandybrown seagreen seashell sienna silver skyblue slateblue ' +
    'slategray slategrey snow springgreen steelblue tan teal thistle tomato turquoise violet ' +
    'wheat white whitesmoke yellow yellowgreen'
  ).split(' '),
);

const COLOR_LITERAL_PATTERNS = [
  /#[0-9a-f]{3,4}\b/gi,
  /#[0-9a-f]{6}\b/gi,
  /#[0-9a-f]{8}\b/gi,
  /\brgba?\(/gi,
  /\bhsla?\(/gi,
];

const ALLOW_COMMENT = /design-token-allow:\s*(.+?)\s*(?:\*\/)?$/;

const GLYPH_RANGES = [
  [0x00d7, 0x00d7], // × multiplication sign
  [0x203c, 0x203c], // ‼
  [0x2049, 0x2049], // ⁉
  [0x2139, 0x2139], // ℹ
  [0x2190, 0x21ff], // ← ↑ → ↓ ↻ ↺ ⇄ ⇅
  [0x2300, 0x23ff], // ⌃ ⌄ ⌕ ⌘ ⌫ ⌧ ⌨
  [0x25a0, 0x25ff], // ▾ ▸ ◀ ▶ ■ □ ▲ ▼ ◊ ○ ●
  [0x2600, 0x27bf], // ☀ ✓ ✔ ✗ ✖ ✕ ⚠ ⚡
  [0x2b00, 0x2bff], // ⬆ ⬛ ⭐
  [0xfe0f, 0xfe0f], // VS16 presentation selector
  [0x1f000, 0x1faff], // pictographs
];

const GLYPH_PATTERN = new RegExp(
  `[${GLYPH_RANGES.map(([from, to]) =>
    from === to ? `\\u{${from.toString(16)}}` : `\\u{${from.toString(16)}}-\\u{${to.toString(16)}}`,
  ).join('')}]`,
  'gu',
);

let cachedPostcss;
function loadPostcss(appRoot) {
  if (cachedPostcss !== undefined) return cachedPostcss;
  const candidates = [
    appRoot ? join(appRoot, 'package.json') : null,
    join(REPO_ROOT, 'spring-ai-rag-webui/package.json'),
    join(REPO_ROOT, 'spring-ai-rag-operator-console/package.json'),
  ].filter(Boolean);

  for (const candidate of candidates) {
    try {
      const req = createRequire(candidate);
      cachedPostcss = req('postcss');
      return cachedPostcss;
    } catch {
      // Try next candidate.
    }
  }
  cachedPostcss = null;
  return null;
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

function collectBaseDefinitions(paths, appRoot, generatedSources) {
  const defined = new Set();
  for (const path of paths) {
    if (!path.endsWith('.css')) continue;
    const relativePath = relative(appRoot, path);
    if (generatedSources.has(relativePath)) {
      // Generated stylesheets may also emit app-specific semantic aliases
      // (such as operator-console's `--background: var(--color-bg)`).
      for (const match of readFileSync(path, 'utf8').matchAll(/(--[a-z0-9-]+)\s*:/gi)) {
        defined.add(match[1]);
      }
      continue;
    }
    for (const match of readFileSync(path, 'utf8').matchAll(/(--[a-z0-9-]+)\s*:/gi)) {
      defined.add(match[1]);
    }
  }
  return defined;
}

function countColorLiterals(line) {
  let count = 0;
  for (const pattern of COLOR_LITERAL_PATTERNS) {
    count += line.split(pattern).length - 1;
  }
  return count;
}

function findNamedColors(line) {
  if (!line.includes(':')) return [];
  const declaration = line.slice(line.indexOf(':') + 1);
  const found = [];
  for (const word of declaration.matchAll(/\b([a-z]{3,20})\b/gi)) {
    const candidate = word[1].toLowerCase();
    if (NAMED_COLORS.has(candidate) && !STRUCTURAL_KEYWORDS.has(candidate)) {
      found.push(candidate);
    }
  }
  return found;
}

export function stripComments(source) {
  let out = '';
  let index = 0;
  let quote = null;
  while (index < source.length) {
    const char = source[index];
    if (quote !== null) {
      if (char === '\\') {
        out += source.slice(index, index + 2);
        index += 2;
        continue;
      }
      if (char === quote) quote = null;
      out += char;
      index += 1;
      continue;
    }
    if (char === '"' || char === "'" || char === '`') {
      quote = char;
      out += char;
      index += 1;
      continue;
    }
    if (char === '/' && source[index + 1] === '/') {
      while (index < source.length && source[index] !== '\n') {
        out += ' ';
        index += 1;
      }
      continue;
    }
    if (char === '/' && source[index + 1] === '*') {
      while (index < source.length && !(source[index] === '*' && source[index + 1] === '/')) {
        out += source[index] === '\n' ? '\n' : ' ';
        index += 1;
      }
      out += '  ';
      index += 2;
      continue;
    }
    out += char;
    index += 1;
  }
  return out;
}

function findCssSyntaxErrors(source, appRoot = null) {
  const errors = [];
  const postcss = loadPostcss(appRoot);
  if (postcss) {
    try {
      postcss.parse(source);
    } catch (error) {
      const line = error.line ?? 1;
      const reason = String(error.reason ?? error.message ?? 'unparsable stylesheet')
        .replace(/\s+/g, ' ')
        .trim()
        .slice(0, 120);
      errors.push({ line, reason });
    }
    return errors;
  }

  // Fallback balanced-brace check if postcss is unavailable in a minimal app.
  const stripped = stripComments(source);
  let depth = 0;
  let line = 1;
  for (let i = 0; i < stripped.length; i += 1) {
    const ch = stripped[i];
    if (ch === '\n') line += 1;
    else if (ch === '{') depth += 1;
    else if (ch === '}') {
      depth -= 1;
      if (depth < 0) {
        errors.push({ line, reason: 'Unexpected }' });
        return errors;
      }
    }
  }
  if (depth > 0) {
    errors.push({ line, reason: 'Unclosed block' });
  }
  return errors;
}

export function scanFile(path, context) {
  const appRoot = context.appRoot ?? fileURLToPath(new URL('../../..', import.meta.url));
  const relativePath = relative(appRoot, path);
  return scanSource(relativePath, readFileSync(path, 'utf8'), context);
}

export function scanSource(relativePath, source, context) {
  const isTest = isTestFile(relativePath);
  const isCss = relativePath.endsWith('.css');
  const generatedSources = context.generatedSources ?? DEFAULT_GENERATED_SOURCES;
  const isGenerated = generatedSources.has(relativePath);
  const rawLines = source.split(/\r?\n/);
  const codeLines = stripComments(source).split(/\r?\n/);
  const violations = [];
  const exemptFromDebt = isTest || isGenerated;

  if (isCss && !isTest) {
    for (const { line, reason } of findCssSyntaxErrors(source, context.appRoot ?? null)) {
      violations.push({
        file: relativePath,
        kind: 'css-syntax',
        value: reason,
        line,
        allowed: null,
      });
    }
  }

  codeLines.forEach((line, index) => {
    const lineNumber = index + 1;
    const previousLine = index > 0 ? rawLines[index - 1] : '';
    const allowHere = ALLOW_COMMENT.exec(rawLines[index]);
    const inlineAllow = allowHere ?? ALLOW_COMMENT.exec(previousLine);
    const allowed = inlineAllow ? inlineAllow[1].trim() : null;

    if (allowHere && allowed.length < 8) {
      violations.push({
        file: relativePath,
        kind: 'weak-allow-reason',
        value: line.trim().slice(0, 60),
        line: lineNumber,
        allowed: null,
      });
    }

    for (const match of line.matchAll(/var\((--[a-z0-9-]+)/gi)) {
      if (!context.definedVars.has(match[1])) {
        violations.push({
          file: relativePath,
          kind: 'undefined-variable',
          value: match[1],
          line: lineNumber,
          allowed: null,
        });
      }
    }

    if (!exemptFromDebt) {
      if (/z-index\s*:\s*-?\d+\s*;/.test(line)) {
        violations.push({
          file: relativePath,
          kind: 'numeric-z-index',
          value: line.trim().slice(0, 40),
          line: lineNumber,
          allowed,
        });
      }

      if (isCss) {
        const literals = countColorLiterals(line);
        for (let i = 0; i < literals; i += 1) {
          violations.push({
            file: relativePath,
            kind: 'raw-color',
            value: 'literal',
            line: lineNumber,
            allowed,
          });
        }
        for (const name of findNamedColors(line)) {
          violations.push({
            file: relativePath,
            kind: 'raw-color',
            value: name,
            line: lineNumber,
            allowed,
          });
        }
      }

      if (/transition\s*:[^;]*\ball\b/.test(line)) {
        violations.push({
          file: relativePath,
          kind: 'transition-all',
          value: line.trim().slice(0, 40),
          line: lineNumber,
          allowed,
        });
      }

      if (/letter-spacing\s*:\s*(-?[0-9.]+(?:px|em|rem|ex|ch|%)?)/.test(line)) {
        const match = /letter-spacing\s*:\s*(-?[0-9.]+(?:px|em|rem|ex|ch|%)?)/.exec(line);
        if (match && Number.parseFloat(match[1]) !== 0) {
          violations.push({
            file: relativePath,
            kind: 'letter-spacing',
            value: match[1],
            line: lineNumber,
            allowed,
          });
        }
      }

      if (/!important/.test(line) && !line.includes('design-token-allow')) {
        violations.push({
          file: relativePath,
          kind: 'important',
          value: line.trim().slice(0, 40),
          line: lineNumber,
          allowed,
        });
      }

      for (const match of line.matchAll(
        /var\((--(?:color-background|color-bg-secondary|color-hover|color-text-secondary|bg-primary|bg-secondary|border-color|text-secondary))\)/g,
      )) {
        violations.push({
          file: relativePath,
          kind: 'legacy-alias',
          value: match[1],
          line: lineNumber,
          allowed,
        });
      }

      for (const match of line.matchAll(GLYPH_PATTERN)) {
        if (match[0] === '\u{FE0F}') continue;
        violations.push({
          file: relativePath,
          kind: 'emoji-glyph',
          value: match[0],
          line: lineNumber,
          allowed,
        });
      }
    }

    for (const match of line.matchAll(/from\s+'([^']*\.module\.css)'/g)) {
      const specifier = match[1];
      const importingFile = relativePath.split('/').pop();
      const ownsModule = specifier === `./${importingFile.replace('.tsx', '.module.css')}`;
      const importsAnotherPage = specifier.includes('../pages/') || specifier.includes('/pages/');
      if (!ownsModule && importsAnotherPage) {
        violations.push({
          file: relativePath,
          kind: 'cross-page-import',
          value: specifier,
          line: lineNumber,
          allowed,
        });
      }
    }
  });

  return violations;
}

export function fingerprint(violation) {
  return `${violation.file}|${violation.kind}|${violation.value}`;
}

export function countUnresolved(violations) {
  const counts = new Map();
  for (const violation of violations) {
    if (violation.allowed !== null) continue;
    const key = fingerprint(violation);
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  return counts;
}

export function compareToBaseline(counts, entries, violations) {
  const errors = [];
  for (const [key, count] of counts) {
    const allowed = entries[key] ?? 0;
    if (count > allowed) {
      const sample = violations.find(violation => fingerprint(violation) === key);
      errors.push(
        `${key}: ${count} occurrence(s), baseline allows ${allowed}` +
          (sample ? ` (first at ${sample.file}:${sample.line})` : ''),
      );
    }
  }
  for (const [key, allowed] of Object.entries(entries)) {
    const actual = counts.get(key) ?? 0;
    if (actual < allowed) {
      errors.push(
        `${key}: baseline is stale (allows ${allowed}, found ${actual}). ` +
          'Lower the entry or drop it at zero so the debt cannot silently regrow.',
      );
    }
  }
  return errors;
}

export function readBaseline(path, appRoot = process.cwd()) {
  let text;
  try {
    text = readFileSync(path, 'utf8');
  } catch (error) {
    if (error.code === 'ENOENT') return { version: 1, entries: {} };
    throw new Error(
      `Cannot read ${relative(appRoot, path)}: ${error.message}. ` +
        'An unreadable baseline is a failed gate, not an empty one.',
    );
  }
  try {
    return JSON.parse(text);
  } catch (error) {
    throw new Error(
      `${relative(appRoot, path)} is not valid JSON: ${error.message}. ` +
        'Fix or delete the file; a corrupt baseline cannot be trusted to record debt.',
    );
  }
}

function getArg(argv, flag) {
  const index = argv.indexOf(flag);
  return index !== -1 && argv[index + 1] ? argv[index + 1] : null;
}

export function runDesignSystemGate({
  appRoot,
  baselinePath = join(appRoot, 'design-tokens/design-debt-baseline.json'),
  legacyBaselinePath = join(appRoot, 'scripts/design-token-color-baseline.json'),
  generatedSources = DEFAULT_GENERATED_SOURCES,
  writeBaseline = false,
}) {
  const sourceRoot = join(appRoot, 'src');
  const { model } = buildOutputs(readFileSync(SOURCE_PATH, 'utf8'));
  const paths = walk(sourceRoot);
  const definedVars = new Set([
    ...model.cssVarToToken.keys(),
    ...collectBaseDefinitions(paths, appRoot, generatedSources),
  ]);
  const context = { appRoot, definedVars, generatedSources };

  const violations = paths.flatMap(path => scanFile(path, context));
  const counts = countUnresolved(violations);
  const waived = violations.length - [...counts.values()].reduce((a, b) => a + b, 0);

  if (writeBaseline) {
    const entries = Object.fromEntries([...counts.entries()].sort(([a], [b]) => a.localeCompare(b)));
    writeFileSync(
      baselinePath,
      `${JSON.stringify(
        {
          version: 1,
          description:
            'Versioned design-debt baseline. Fingerprint = file|kind|value. Counts may only decrease; ' +
            'new violations, increased counts and stale over-sized entries all fail `npm run check:design-system`.',
          entries,
        },
        null,
        2,
      )}\n`,
    );
    console.log(
      `Recorded ${Object.keys(entries).length} design-debt fingerprint(s) in ${relative(appRoot, baselinePath)}`,
    );
    return;
  }

  const baseline = readBaseline(baselinePath, appRoot);
  const errors = compareToBaseline(counts, baseline.entries ?? {}, violations);

  let legacyText;
  try {
    legacyText = readFileSync(legacyBaselinePath, 'utf8');
  } catch (error) {
    if (error.code !== 'ENOENT') {
      errors.push(
        `Cannot read ${relative(appRoot, legacyBaselinePath)}: ${error.message}. ` +
          'Treat it as failed, not as absent.',
      );
    }
  }
  if (legacyText !== undefined) {
    try {
      const legacy = JSON.parse(legacyText);
      if (Object.keys(legacy).length > 0) {
        errors.push(
          `${relative(appRoot, legacyBaselinePath)} must stay empty; colour debt now lives in ` +
            `${relative(appRoot, baselinePath)} (found ${Object.keys(legacy).length} entr(ies)).`,
        );
      }
    } catch (error) {
      errors.push(
        `${relative(appRoot, legacyBaselinePath)} is not valid JSON: ${error.message}. ` +
          'A file that cannot be parsed cannot be asserted empty.',
      );
    }
  }

  if (errors.length > 0) {
    console.error(`[${relative(REPO_ROOT, appRoot) || '.'}] Design system violations:`);
    for (const error of errors) console.error(`- ${error}`);
    if (violations.some(v => v.allowed !== null)) {
      console.error(
        '\nFix the violations, or record a justified inline exemption with ' +
          '`/* design-token-allow: <reason> */` on the same or previous line.',
      );
    }
    if (violations.some(v => v.kind === 'css-syntax')) {
      console.error('\ncss-syntax violations cannot be waived. Fix the stylesheet.');
    }
    process.exitCode = 1;
    return;
  }

  const waivedNote = waived > 0 ? `, ${waived} occurrence(s) waived inline` : '';
  console.log(
    `[${relative(REPO_ROOT, appRoot) || '.'}] Design system policy passed; ` +
      `${definedVars.size} token/var names defined, ` +
      `${counts.size} unresolved debt fingerprint(s)${waivedNote}, ` +
      `${Object.keys(baseline.entries ?? {}).length} baselined.`,
  );
}

if (isMainModule(import.meta.url)) {
  const argv = process.argv.slice(2);
  const appArg = getArg(argv, '--app');
  const appRoot = appArg ? resolve(process.cwd(), appArg) : process.cwd();
  const baselineArg = getArg(argv, '--baseline');
  const generatedArg = getArg(argv, '--generated');
  const generatedSources = generatedArg
    ? new Set([...DEFAULT_GENERATED_SOURCES, ...generatedArg.split(',').map(s => s.trim())])
    : DEFAULT_GENERATED_SOURCES;

  runDesignSystemGate({
    appRoot,
    baselinePath: baselineArg
      ? resolve(appRoot, baselineArg)
      : join(appRoot, 'design-tokens/design-debt-baseline.json'),
    generatedSources,
    writeBaseline: argv.includes('--write-baseline'),
  });
}
