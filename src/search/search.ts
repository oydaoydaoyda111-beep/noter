import type { Store } from '../state/workspace';
import type { Note } from '../types';
import { el, button, emptyState } from '../ui/dom';
import { icon } from '../ui/icons';
import { nameEmoji } from '../ui/emoji';

/** Matches the query as typed, ignoring case. */
export function pattern(query: string): RegExp {
  // The editor keeps invisible and non-breaking spaces in its text, and dotted İ has no case pair in regular expressions.
  const source = Array.from(query, letter => /\s/.test(letter) ? '\\s' : /[iİ]/.test(letter) ? '[iIİ]' : letter.replace(/[\\^$.*+?()[\]{}|/]/g, '\\$&')).join('\\u200b*');
  return new RegExp(source, 'giu');
}

export function highlight(text: string, query: string): DocumentFragment {
  const fragment = document.createDocumentFragment();
  let start = 0;
  for (const match of text.matchAll(pattern(query))) {
    fragment.append(document.createTextNode(text.slice(start, match.index)), el('mark', '', match[0]));
    start = match.index + match[0].length;
  }
  fragment.append(document.createTextNode(text.slice(start)));
  return fragment;
}

function excerpt(note: Note, query: string): string {
  const plain = note.markdown.replace(/\[\[(?:[^\]|\n]*\|)?([^\]\n]+)\]\]/g, '$1').replace(/\[([^\]]+)\]\([^)]+\)/g, '$1').replace(/^\s*[-+*]\s+(?:\[[ xX]\]\s+)?/gm, '').replace(/[`*_#>]/g, '').replace(/\s+/g, ' ').trim();
  const match = plain.search(pattern(query));
  const start = Math.max(0, match - 30);
  return (start > 0 ? '…' : '') + plain.slice(start, start + 110) + (plain.length > start + 110 ? '…' : '');
}

export function createSearch(input: HTMLInputElement, clear: HTMLButtonElement, results: HTMLElement, tree: HTMLElement, label: HTMLElement, filters: HTMLElement, store: Store, open: (id: string, query: string) => void, closed: () => void) {
  results.setAttribute('role', 'region');
  input.setAttribute('aria-controls', results.id);
  label.setAttribute('aria-live', 'polite');
  label.setAttribute('aria-atomic', 'true');
  const scopes = [
    { id: 'all', label: 'All', placeholder: 'Search anything…', hint: 'note names, contents, and folder paths' },
    { id: 'names', label: 'Names', placeholder: 'Search note names…', hint: 'note names' },
    { id: 'contents', label: 'Contents', placeholder: 'Search note contents…', hint: 'note contents' },
    { id: 'folders', label: 'Folders', placeholder: 'Search folder paths…', hint: 'folder paths' },
  ] as const;
  let scope: typeof scopes[number] = scopes[0];
  const controls = scopes.map(option => {
    const control = button(`${option.label}: search ${option.hint}`, 'search-filter');
    control.textContent = option.label;
    control.setAttribute('aria-pressed', String(option.id === scope.id));
    control.onclick = () => {
      scope = option;
      controls.forEach((item, index) => item.setAttribute('aria-pressed', String(scopes[index].id === scope.id)));
      input.placeholder = scope.placeholder;
      input.setAttribute('aria-label', `Search ${scope.hint}`);
      clearTimeout(timer);
      render();
    };
    return control;
  });
  filters.replaceChildren(...controls);
  let timer: ReturnType<typeof setTimeout> | undefined;
  let shownQuery = '', limit = 100;
  const setResultLabel = (text: string) => { if (label.textContent !== text) label.textContent = text; };

  function render() {
    const query = input.value.trim();
    const wasSearching = !results.hidden;
    results.hidden = !query; tree.hidden = !!query; clear.hidden = !input.value;
    results.replaceChildren();
    if (!query) { shownQuery = ''; limit = 100; setResultLabel('Workspace'); if (wasSearching) closed(); return; }
    const key = `${scope.id} ${query}`;
    if (key !== shownQuery) { shownQuery = key; limit = 100; }
    const expression = pattern(query), includes = (text: string) => text.search(expression) >= 0;
    const paths = new Map<string, string[]>();
    const notes = Object.values(store.workspace.nodes).filter((node): node is Note => node.type === 'note')
      .filter(note => {
        const nameMatch = includes(note.name);
        const contentMatch = includes(note.markdown);
        const path = store.path(note.id); paths.set(note.id, path);
        const folderMatch = includes(path.join(' / '));
        if (scope.id === 'names') return nameMatch;
        if (scope.id === 'contents') return contentMatch;
        if (scope.id === 'folders') return folderMatch;
        return nameMatch || contentMatch || folderMatch;
      })
      .sort((a, b) => Number(includes(b.name)) - Number(includes(a.name)) || a.name.localeCompare(b.name));
    setResultLabel(`${notes.length} ${notes.length === 1 ? 'result' : 'results'}`);
    if (!notes.length) { results.append(emptyState('No matching notes', `Searching ${scope.hint}. Try another word or change the filter.`)); return; }
    for (const note of notes.slice(0, limit)) {
      const control = button(`Open ${note.name}`, `search-result${store.workspace.activeNoteId === note.id ? ' is-active' : ''}`);
      if (store.workspace.activeNoteId === note.id) control.setAttribute('aria-current', 'true');
      const title = el('span', 'result-title');
      if (!nameEmoji(note.name)) title.append(icon('note'));
      const name = el('span'); name.append(highlight(note.name, query)); title.append(name);
      const found = note.markdown.match(expression)?.length ?? 0;
      if (found > 1) { const total = el('span', 'result-count', String(found)); total.title = `${found} matches in this note`; title.append(total); }
      const preview = el('span', 'result-excerpt'); preview.append(highlight(excerpt(note, query), query));
      const path = paths.get(note.id) ?? [];
      control.append(title, preview);
      if (path.length) {
        const location = el('span', 'result-path');
        location.append(highlight(path.join(' / '), query));
        control.append(location);
      }
      control.onclick = () => open(note.id, query); results.append(control);
    }
    if (notes.length > limit) {
      const more = button(`Show all ${notes.length} results`, 'button-secondary search-more'); more.textContent = `Show all ${notes.length} results`;
      more.onclick = () => { const next = limit; limit = Infinity; render(); results.querySelectorAll('button')[next]?.focus(); };
      results.append(more);
    }
  }

  function leaveSearch() {
    input.value = ''; render(); input.blur();
    (tree.querySelector<HTMLButtonElement>('.tree-row.is-active .tree-control') ?? tree.querySelector<HTMLButtonElement>('.tree-control, .text-button'))?.focus();
  }

  input.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(render, 90); });
  input.addEventListener('keydown', event => {
    if (event.isComposing) return;
    if (event.key === 'ArrowDown') { clearTimeout(timer); render(); event.preventDefault(); results.querySelector('button')?.focus(); }
    if (event.key === 'Escape') {
      event.preventDefault(); leaveSearch();
    }
    if (event.key === 'Enter') { clearTimeout(timer); render(); results.querySelector('button')?.click(); }
  });
  results.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      event.preventDefault(); leaveSearch();
      return;
    }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
    const controls = Array.from(results.querySelectorAll('button'));
    if (!controls.length) return;
    event.preventDefault();
    if (event.key === 'Home') { controls[0].focus(); return; }
    if (event.key === 'End') { controls[controls.length - 1].focus(); return; }
    const index = controls.indexOf(document.activeElement as HTMLButtonElement);
    const next = index + (event.key === 'ArrowDown' ? 1 : -1);
    if (next < 0) input.focus(); else controls[Math.min(next, controls.length - 1)]?.focus();
  });
  clear.onclick = () => { input.value = ''; render(); input.focus(); };
  return {
    render,
    focus() { input.focus(); input.select(); },
    reset() { clearTimeout(timer); input.value = ''; render(); },
  };
}
