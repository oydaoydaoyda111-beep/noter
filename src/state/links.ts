import type { Note, WorkspaceNode } from '../types';

type Nodes = Record<string, WorkspaceNode>;

const FENCE = /^\s*(?:>\s*)*(`{3,}(?=[^`]*$)|~{3,})/;
const WIKI_LINK = /\\.|(`+)(?!`).*?(?<!`)\1(?!`)|\[\[([^[\]\n|#]+?)(#[^[\]\n|]*?)?(\\?\|[^[\]\n]*)?\]\]/g;
const RELATIVE_LINK = /\\.|(`+)(?!`).*?(?<!`)\1(?!`)|(\[[^\]\n]*\]\()(<[^>\n]+>|[^\s)]+)/g;
const FILE_LINK = /\\.|(`+)(?!`).*?(?<!`)\1(?!`)|(!?)\[([^\]\n]+)\]\((<[^<>\n]+>|(?:[^\s()]|\([^\s()]*\))+)(?:\s+"[^"]*")?\)/g;

export function notePath(nodes: Nodes, id: string): string {
  const names: string[] = [];
  for (let node: WorkspaceNode | undefined = nodes[id]; node; node = node.parentId ? nodes[node.parentId] : undefined) names.unshift(node.name);
  return names.join('/');
}

const FIXED_ADDRESS = /^(?:[a-z][a-z\d+.-]*:|[#/\\?])/i;

/** The path in a relative Markdown link to a note file, or null for any other address. */
export function noteFile(address: string): string | null {
  const url = address.startsWith('<') ? address.slice(1, -1) : address, path = url.replace(/[?#].*$/, '');
  return !FIXED_ADDRESS.test(url) && /\.md$/i.test(path) ? path : null;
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

/** A note's folders and name as they are on disk. shortcut: ignores the "(2)" added when two names give the same file; use the manifest paths if that matters. */
function filePath(nodes: Nodes, id: string): string[] {
  return notePath(nodes, id).split('/').map(name => name.replace(/[\u0000-\u001f\u007f-\u009f<>:"|?*\\]/g, '_').trim().replace(/[. ]+$/, ''));
}

/** Finds the note a relative link such as `../Work/Plan.md` in note [from] points to. */
export function fileResolver(nodes: Nodes) {
  const files = new Map(notesIn(nodes).map(note => [filePath(nodes, note.id).join('/').toLowerCase(), note.id]));
  return (from: string, address: string): string | null => {
    const path = noteFile(address), target = filePath(nodes, from).slice(0, -1);
    if (!path) return null;
    for (const segment of path.split('/')) {
      if (segment === '..') { if (!target.length) return null; target.pop(); }
      else if (segment !== '.') target.push(decoded(segment));
    }
    return files.get(target.join('/').slice(0, -3).toLowerCase()) ?? null;
  };
}

export interface Backlink { id: string; name: string; context: string }

/** Notes with a link that opens note [id], each with the first line containing one. */
export function backlinks(nodes: Nodes, id: string): Backlink[] {
  const resolve = noteResolver(nodes), resolveFile = fileResolver(nodes), result: Backlink[] = [];
  for (const note of notesIn(nodes)) {
    if (note.id === id || !/\[\[|\]\(/.test(note.markdown)) continue;
    let found: string | undefined;
    rewriteLines(note.markdown, line => {
      if (found === undefined && (line.includes('[[') || line.includes('](')) && (Array.from(line.matchAll(WIKI_LINK)).some(match => match[2] && resolve(match[2])?.id === id)
        || Array.from(line.matchAll(FILE_LINK)).some(match => match[4] && !match[2] && resolveFile(note.id, match[4]) === id))) found = line;
      return line;
    });
    if (found === undefined) continue;
    const context = found.replace(WIKI_LINK, (match, _ticks, target?: string, _heading?: string, label = '') => target ? label.replace(/^\\?\|/, '') || target : match)
      .replace(FILE_LINK, (match, _ticks, image?: string, label?: string, address?: string) => label && address && !image && noteFile(address) ? label : match)
      .replace(/^\s*(?:[-*+>]|#{1,6}|\d+\.)\s+(?:\[[ xX]\]\s+)?/, '').trim();
    result.push({ id: note.id, name: note.name, context });
  }
  return result.sort((a, b) => a.name.localeCompare(b.name));
}

/** Runs [change] on note names or folders, then updates the links that would stop reaching their note. Returns the edited note IDs. */
export function relink(nodes: Nodes, change: () => void): string[] {
  const before = noteResolver(nodes);
  const files = new Map(notesIn(nodes).map(note => [note.id, filePath(nodes, note.id)]));
  const ids = new Map(Array.from(files, ([id, path]) => [path.join('/').toLowerCase(), id]));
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
  const locate = (path: string[]) => {
    const file = path.join('/'), id = /\.md$/i.test(file) ? ids.get(file.slice(0, -3).toLowerCase()) : undefined;
    if (!id || !nodes[id]) return undefined;
    const next = filePath(nodes, id);
    next[next.length - 1] += file.slice(-3);
    return next;
  };
  const changed: string[] = [];
  for (const note of notesIn(nodes)) {
    let markdown = note.markdown;
    if (markdown.includes('[[')) markdown = rewriteLines(markdown, line => line.replace(WIKI_LINK, (match, _ticks, target?: string, heading = '', label = '') => {
      const next = target && updated(target);
      return !next || next === target ? match : `[[${next}${heading}${label}]]`;
    }));
    if (markdown.includes('](')) markdown = rebaseLinks(markdown, files.get(note.id)!.slice(0, -1), filePath(nodes, note.id).slice(0, -1), locate);
    if (markdown !== note.markdown) { note.markdown = markdown; note.updatedAt = Date.now(); changed.push(note.id); }
  }
  return changed;
}

const decoded = (segment: string) => { try { return decodeURIComponent(segment); } catch { return segment; } };

/**
 * Keeps relative links and images working when a note's folder changes from [from] to [to], or a linked note moves.
 * [locate] gives the new path of a linked note; every other file stays where it is.
 */
export function rebaseLinks(markdown: string, from: string[], to: string[], locate: (path: string[]) => string[] | undefined = () => undefined): string {
  return rewriteLines(markdown, line => line.replace(RELATIVE_LINK, (match, _ticks, start?: string, destination?: string) => {
    if (!start || !destination) return match;
    const angled = destination.startsWith('<'), url = angled ? destination.slice(1, -1) : destination;
    if (FIXED_ADDRESS.test(url)) return match;
    const [, path, suffix] = url.match(/^([^?#]*)(.*)$/)!;
    const encode = (name: string) => angled ? name : encodeURIComponent(name).replace(/\(/g, '%28').replace(/\)/g, '%29');
    const resolve = (folder: string[]) => {
      const target = [...folder];
      for (const segment of path.split('/')) {
        if (segment === '..') { if (!target.length) return undefined; target.pop(); }
        else if (segment !== '.') target.push(segment);
      }
      return target;
    };
    const old = resolve(from.map(encode));
    if (!old) return match;
    const located = locate(old.map(decoded)), target = located?.map(encode) ?? old, names = target.map(decoded);
    if (resolve(to.map(encode))?.map(decoded).join('/').toLowerCase() === names.join('/').toLowerCase()) return match;
    let shared = 0;
    while (shared < to.length && shared < names.length - 1 && to[shared] === names[shared]) shared++;
    const next = '../'.repeat(to.length - shared) + target.slice(shared).join('/') + suffix;
    return start + (angled ? `<${next}>` : next);
  }));
}
