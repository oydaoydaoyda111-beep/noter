import type { Note, WorkspaceNode } from '../types';

type Nodes = Record<string, WorkspaceNode>;

const FENCE = /^\s*(?:>\s*)*(`{3,}(?=[^`]*$)|~{3,})/;
const WIKI_LINK = /\\.|(`+)(?!`).*?(?<!`)\1(?!`)|\[\[([^[\]\n|#]+?)(#[^[\]\n|]*?)?(\\?\|[^[\]\n]*)?\]\]/g;
const RELATIVE_LINK = /\\.|(`+)(?!`).*?(?<!`)\1(?!`)|(\[[^\]\n]*\]\()(<[^>\n]+>|[^\s)]+)/g;

export function notePath(nodes: Nodes, id: string): string {
  const names: string[] = [];
  for (let node: WorkspaceNode | undefined = nodes[id]; node; node = node.parentId ? nodes[node.parentId] : undefined) names.unshift(node.name);
  return names.join('/');
}

const notesIn = (nodes: Nodes) => Object.values(nodes).filter((node): node is Note => node.type === 'note');

/** Obsidian-style targets: a note name, or a folder path when names repeat; headings after # are ignored. */
export function noteResolver(nodes: Nodes) {
  const names = new Map<string, string>(), paths = new Map<string, string>();
  for (const note of notesIn(nodes)) {
    const name = note.name.toLowerCase(), path = notePath(nodes, note.id).toLowerCase();
    if (!names.has(name)) names.set(name, note.id);
    if (!paths.has(path)) paths.set(path, note.id);
  }
  return (target: string): { id: string; exact: boolean } | null => {
    const wanted = target.split('#')[0].trim().replace(/\.md$/i, '').toLowerCase();
    const exact = wanted.includes('/') ? paths.get(wanted) : undefined;
    const id = exact ?? names.get(wanted.split('/').pop()!);
    return id ? { id, exact: !!exact } : null;
  };
}

/** Rewrites Markdown outside fenced code; [replace] sees one line at a time. */
function rewriteLines(markdown: string, replace: (line: string) => string): string {
  let fence = '';
  return markdown.split('\n').map(line => {
    const marker = line.trimEnd().match(FENCE)?.[1];
    if (fence) {
      if (marker?.startsWith(fence) && line.trimEnd().endsWith(marker)) fence = '';
      return line;
    }
    if (marker) { fence = marker; return line; }
    return replace(line);
  }).join('\n');
}

/** Runs [change] on note names or folders, then updates the links that would stop reaching their note. Returns the edited note IDs. */
export function relink(nodes: Nodes, change: () => void): string[] {
  const before = noteResolver(nodes);
  change();
  const after = noteResolver(nodes);
  const counts = new Map<string, number>();
  for (const note of notesIn(nodes)) counts.set(note.name.toLowerCase(), (counts.get(note.name.toLowerCase()) ?? 0) + 1);
  const targets = new Map<string, string>();
  const updated = (target: string): string => {
    const known = targets.get(target);
    if (known !== undefined) return known;
    const old = before(target), now = after(target);
    let next = target;
    if (old && nodes[old.id] && (now?.id !== old.id || (old.exact && !now.exact))) {
      const name = nodes[old.id].name;
      const link = target.includes('/') || counts.get(name.toLowerCase())! > 1 ? notePath(nodes, old.id) : name;
      // Links cannot contain these characters, so the old target is kept instead of writing a broken one.
      if (!/[[\]|#^]/.test(link)) next = link;
    }
    targets.set(target, next);
    return next;
  };
  const changed: string[] = [];
  for (const note of notesIn(nodes)) {
    if (!note.markdown.includes('[[')) continue;
    const markdown = rewriteLines(note.markdown, line => line.replace(WIKI_LINK, (match, _ticks, target?: string, heading = '', label = '') => {
      const next = target && updated(target);
      return !next || next === target ? match : `[[${next}${heading}${label}]]`;
    }));
    if (markdown !== note.markdown) { note.markdown = markdown; note.updatedAt = Date.now(); changed.push(note.id); }
  }
  return changed;
}

const decoded = (segment: string) => { try { return decodeURIComponent(segment); } catch { return segment; } };

/**
 * Keeps relative links and images working after a note moves from folder [from] to folder [to].
 * Links to notes inside [moved], the folder that moved together with the note, stay as they are; other files do not move.
 */
export function rebaseLinks(markdown: string, from: string[], to: string[], moved?: string[]): string {
  return rewriteLines(markdown, line => line.replace(RELATIVE_LINK, (match, _ticks, start?: string, destination?: string) => {
    if (!start || !destination) return match;
    const angled = destination.startsWith('<'), url = angled ? destination.slice(1, -1) : destination;
    if (/^(?:[a-z][a-z\d+.-]*:|[#/\\?])/i.test(url)) return match;
    const [, path, suffix] = url.match(/^([^?#]*)(.*)$/)!;
    const encode = (name: string) => angled ? name : encodeURIComponent(name).replace(/\(/g, '%28').replace(/\)/g, '%29');
    const target = from.map(encode);
    for (const segment of path.split('/')) {
      if (segment === '..') { if (!target.length) return match; target.pop(); }
      else if (segment !== '.') target.push(segment);
    }
    const names = target.map(decoded);
    if (moved && /\.md$/i.test(names.at(-1)!) && names.length > moved.length && moved.every((name, index) => name === names[index])) return match;
    let shared = 0;
    while (shared < to.length && shared < names.length - 1 && to[shared] === names[shared]) shared++;
    const next = '../'.repeat(to.length - shared) + target.slice(shared).join('/') + suffix;
    return start + (angled ? `<${next}>` : next);
  }));
}
