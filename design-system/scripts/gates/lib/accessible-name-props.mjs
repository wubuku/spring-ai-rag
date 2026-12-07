/**
 * Discover custom-component props that forward a `string` value into an
 * accessible-name attribute (`aria-label` or `title`).
 *
 * @typedef {{relPath: string, source: string}} SourceFile
 */

function forwardedProps(source) {
  const out = new Set();
  for (const m of source.matchAll(
    /\baria-label=\{(\w+)\}|\btitle=\{(\w+)\}|\btitle=\{[^}]*\?\?\s*(\w+)\}/g,
  )) {
    const name = m[1] || m[2] || m[3];
    if (name) out.add(name);
  }
  return out;
}

function componentNames(source) {
  const names = new Set();
  for (const m of source.matchAll(/(?:export\s+)?(?:default\s+)?function\s+([A-Z]\w+)/g)) {
    names.add(m[1]);
  }
  for (const m of source.matchAll(
    /(?:export\s+)?(?:const|let)\s+([A-Z]\w+)\s*(?::[^=]+)?=\s*(?:\([^)]*\)|\w+)\s*=>/g,
  )) {
    names.add(m[1]);
  }
  return names;
}

/**
 * @param {SourceFile[]} sources
 * @param {string} [root]
 * @returns {Map<string, Set<string>>}
 */
export function collectAccessibleNameProps(sources, root = '') {
  const props = new Map();
  for (const { relPath, source } of sources) {
    if (root && !relPath.startsWith(root)) continue;
    const declared = [...forwardedProps(source)].filter(
      (name) => new RegExp(`\\b${name}\\??\\s*:\\s*string\\b`).test(source),
    );
    if (declared.length === 0) continue;
    for (const component of componentNames(source)) {
      if (!props.has(component)) props.set(component, new Set());
      for (const name of declared) props.get(component).add(name);
    }
  }
  return props;
}

export function describeAccessibleNameProps(props) {
  return [...props.entries()]
    .map(([component, names]) => `${component}.${[...names].join('/')}`)
    .join(', ');
}
