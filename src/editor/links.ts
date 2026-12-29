import { button, el } from '../ui/dom';
import { currentBlock, selectionRange, textBeforeCaret } from './selection';

export interface NoteMatch { target: string; name: string; detail: string }
export interface NoteLinks {
  search(query: string): NoteMatch[];
  /** [file] marks a Markdown link to a note file instead of a `[[Note]]` target. */
  resolve(target: string, file: boolean): string | null;
  open(target: string, file: boolean): void;
}

/** Suggests notes after `[[`; picking one replaces the typed `[[query` with a note link. */
export function createLinkPicker(root: HTMLElement, links: NoteLinks, onPick: (target: string, typed: number) => void, enabled: () => boolean) {
  const menu = el('div', 'slash-menu link-menu');
  const list = el('div', 'slash-options');
  const empty = el('p', 'slash-empty'); empty.setAttribute('role', 'status');
  menu.append(el('div', 'slash-caption', 'Link to a note'), list, el('div', 'slash-footer', '↑ ↓ Navigate   ·   ↵ Link   ·   Esc Close'));
  menu.insertBefore(empty, menu.lastElementChild);
  list.id = `link-options-${crypto.randomUUID()}`; list.setAttribute('role', 'listbox'); list.setAttribute('aria-label', 'Link to a note');
  menu.hidden = true; document.body.append(menu);
  let frame = 0, active = 0;
  let matches: NoteMatch[] = [];
  let dismissed: string | null = null;

  function query() {
    if (!enabled() || document.activeElement !== root) return null;
    const range = selectionRange(root);
    const block = currentBlock(root);
    if (!range?.collapsed || !block || block.closest('pre,code')) return null;
    const before = textBeforeCaret(block, range).replace(/​/g, '');
    const match = before.match(/(?<!\\)\[\[([^[\]\n|]{0,60})$/);
    return match ? { text: match[1], typed: match[0].length, range, key: `${before.length}:${match[1]}` } : null;
  }

  function hide() {
    menu.hidden = true;
    if (root.getAttribute('aria-controls') === list.id) {
      root.removeAttribute('aria-controls'); root.removeAttribute('aria-expanded'); root.removeAttribute('aria-activedescendant');
    }
  }

  function pick(index: number) {
    const current = query(), choice = matches[index];
    hide();
    if (current && choice) onPick(choice.target, current.typed);
  }

  function markActive() {
    list.querySelectorAll('[role="option"]').forEach((option, index) => option.setAttribute('aria-selected', String(index === active)));
    const option = list.children[active] as HTMLElement | undefined;
    if (option?.id) { root.setAttribute('aria-activedescendant', option.id); option.scrollIntoView({ block: 'nearest' }); }
    else if (root.getAttribute('aria-controls') === list.id) root.removeAttribute('aria-activedescendant');
  }

  function render(current: NonNullable<ReturnType<typeof query>>) {
    const text = current.text.trim();
    matches = links.search(text);
    if (text && !matches.some(match => match.name.toLowerCase() === text.toLowerCase())) matches.push({ target: text, name: `Create “${text}”`, detail: 'New note when you open the link' });
    active = Math.min(active, Math.max(0, matches.length - 1));
    list.replaceChildren();
    empty.hidden = !!matches.length; empty.textContent = 'Type a note name.';
    matches.forEach((match, index) => {
      const option = button(match.name, 'slash-option'); option.tabIndex = -1;
      option.id = `${list.id}-option-${index}`; option.setAttribute('role', 'option');
      const copy = el('span', 'slash-option-copy'); copy.append(el('span', 'slash-option-name', match.name), el('span', 'slash-option-hint', match.detail));
      option.append(el('span', 'slash-badge', '↗'), copy);
      option.addEventListener('mousedown', event => event.preventDefault());
      option.onmouseenter = () => { active = index; markActive(); };
      option.onclick = () => pick(index);
      list.append(option);
    });
    menu.hidden = false;
    root.setAttribute('aria-controls', list.id); root.setAttribute('aria-expanded', 'true');
    const anchor = current.range.getClientRects()[0] ?? root.getBoundingClientRect();
    const rect = menu.getBoundingClientRect();
    const below = innerHeight - anchor.bottom - 9 >= rect.height;
    menu.style.left = `${Math.round(Math.max(8, Math.min(anchor.left, innerWidth - rect.width - 8)))}px`;
    menu.style.top = `${Math.round(below ? anchor.bottom + 9 : Math.max(8, anchor.top - rect.height - 9))}px`;
    markActive();
  }

  function update() {
    if (frame) return;
    frame = requestAnimationFrame(() => {
      frame = 0;
      const current = query();
      if (!current || current.key === dismissed) { hide(); if (!current) dismissed = null; return; }
      render(current);
    });
  }

  root.addEventListener('blur', hide);
  document.addEventListener('pointerdown', event => { if (!menu.hidden && !menu.contains(event.target as Node)) { dismissed = query()?.key ?? null; hide(); } });
  root.closest('.editor-scroll')?.addEventListener('scroll', update, { passive: true });
  window.addEventListener('resize', update);

  return {
    update,
    reset() { hide(); dismissed = null; active = 0; },
    handleKey(event: KeyboardEvent) {
      if (menu.hidden || event.ctrlKey || event.metaKey || event.altKey) return false;
      if (event.key === 'Escape') { dismissed = query()?.key ?? null; hide(); event.preventDefault(); return true; }
      if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key) && matches.length) {
        active = event.key === 'Home' ? 0 : event.key === 'End' ? matches.length - 1 : (active + (event.key === 'ArrowDown' ? 1 : -1) + matches.length) % matches.length;
        markActive(); event.preventDefault(); return true;
      }
      if ((event.key === 'Enter' || event.key === 'Tab') && matches.length) { event.preventDefault(); pick(active); return true; }
      return false;
    },
  };
}
