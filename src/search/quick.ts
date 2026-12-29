import type { Store } from '../state/workspace';
import type { Note } from '../types';
import { el } from '../ui/dom';
import { icon } from '../ui/icons';
import { nameEmoji } from '../ui/emoji';
import { highlight } from './search';

/** Jump to a note by typing part of its name or folder; without a query the last opened notes come first. */
export function createQuickOpen(store: Store, open: (id: string) => void) {
  const { activeNoteId, openTabs } = store.workspace;
  let recent = activeNoteId ? [activeNoteId, ...openTabs.filter(id => id !== activeNoteId)] : [...openTabs];
  store.subscribe((change, id) => {
    if (change === 'tabs' && id) recent = [id, ...recent.filter(item => item !== id)];
  });

  function matches(query: string) {
    const notes = Object.values(store.workspace.nodes).filter((node): node is Note => node.type === 'note')
      .map(note => ({ note, path: store.path(note.id).join(' / ') }));
    const words = query.toLowerCase().split(/\s+/).filter(Boolean);
    if (!words.length) {
      const order = new Map(recent.map((id, index) => [id, index]));
      return notes.filter(({ note }) => note.id !== store.workspace.activeNoteId)
        .sort((a, b) => (order.get(a.note.id) ?? Infinity) - (order.get(b.note.id) ?? Infinity) || b.note.updatedAt - a.note.updatedAt);
    }
    const rank = (name: string) => name.startsWith(words[0]) ? 0 : name.includes(` ${words[0]}`) ? 1 : 2;
    return notes.map(entry => ({ ...entry, name: entry.note.name.toLowerCase() }))
      .filter(({ name, path }) => words.every(word => name.includes(word) || path.toLowerCase().includes(word)))
      .map(entry => ({ ...entry, rank: words.every(word => entry.name.includes(word)) ? rank(entry.name) : 3 }))
      .sort((a, b) => a.rank - b.rank || a.note.name.localeCompare(b.note.name));
  }

  return () => {
    const dialog = el('dialog', 'dialog quick-open'); dialog.setAttribute('aria-label', 'Quick open');
    const field = el('div', 'quick-open-field');
    const input = el('input'); input.type = 'text'; input.placeholder = 'Open a note…'; input.autocomplete = 'off'; input.spellcheck = false;
    const list = el('div', 'quick-open-list'); list.id = `quick-open-list-${crypto.randomUUID()}`; list.setAttribute('role', 'listbox'); list.setAttribute('aria-label', 'Notes');
    const empty = el('p', 'quick-open-empty'); empty.setAttribute('role', 'status');
    input.setAttribute('aria-label', 'Note name or folder'); input.setAttribute('role', 'combobox');
    input.setAttribute('aria-expanded', 'true'); input.setAttribute('aria-controls', list.id); input.setAttribute('aria-autocomplete', 'list');
    field.append(icon('search'), input); dialog.append(field, list, empty);
    let selected = 0;

    function select(index: number, scroll = true) {
      const options = list.children;
      options[selected]?.setAttribute('aria-selected', 'false');
      selected = index;
      const option = options[index];
      if (!option) { input.removeAttribute('aria-activedescendant'); return; }
      option.setAttribute('aria-selected', 'true'); input.setAttribute('aria-activedescendant', option.id);
      if (scroll) option.scrollIntoView({ block: 'nearest' });
    }

    function render() {
      const query = input.value.trim(), word = query.split(/\s+/)[0];
      const allMatches = matches(query), found = allMatches.slice(0, 50);
      list.replaceChildren(...found.map(({ note, path }, index) => {
        const option = el('div', 'quick-open-option'); option.id = `${list.id}-option-${index}`; option.setAttribute('role', 'option'); option.setAttribute('aria-selected', 'false');
        if (store.workspace.activeNoteId === note.id) option.setAttribute('aria-current', 'true');
        const name = el('span', 'quick-open-name'); name.append(word ? highlight(note.name, word) : note.name);
        if (!nameEmoji(note.name)) option.append(icon('note'));
        option.append(name, el('span', 'quick-open-path', path));
        option.onclick = () => { dialog.close(); open(note.id); };
        option.onpointermove = () => { if (selected !== index) select(index, false); };
        return option;
      }));
      list.hidden = !found.length;
      input.setAttribute('aria-expanded', String(!!found.length));
      empty.textContent = allMatches.length > found.length ? `Showing the first ${found.length} of ${allMatches.length} matches. Refine your search to narrow the results.` : found.length ? '' : query ? 'No notes match this name or folder.' : 'No other notes yet.';
      select(0);
    }

    input.oninput = render;
    input.onkeydown = event => {
      const count = list.childElementCount;
      if (event.isComposing || !count) return;
      if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
        event.preventDefault(); select(event.key === 'Home' ? 0 : event.key === 'End' ? count - 1 : (selected + (event.key === 'ArrowDown' ? 1 : -1) + count) % count);
      } else if (event.key === 'Enter') { event.preventDefault(); (list.children[selected] as HTMLElement).click(); }
    };
    dialog.onclick = event => {
      const bounds = dialog.getBoundingClientRect();
      if (event.target === dialog && (event.clientX < bounds.left || event.clientX > bounds.right || event.clientY < bounds.top || event.clientY > bounds.bottom)) dialog.close();
    };
    dialog.addEventListener('close', () => dialog.remove(), { once: true });
    document.body.append(dialog); render(); dialog.showModal(); input.focus();
  };
}
