import { button, el } from '../ui/dom';
import { icon } from '../ui/icons';
import { pattern } from './search';

type Field = HTMLInputElement | HTMLSelectElement;
type Match = Range | Field;

const blocks = 'p,h1,h2,h3,h4,h5,h6,li,pre,td,th,.toggle-summary,.database-card-open,.database-card-details > span,.database-calendar-event';
const records = '.database-card-open,.database-card-details,.database-calendar-event';

/** Finds text in the open note. Matches are painted over the page, so the note itself is never changed. */
export function createFind(panel: HTMLElement, root: HTMLElement, scroller: HTMLElement, focusEditor: () => void, replaceRanges: (ranges: Range[], text: string) => Range | null, notify: (message: string) => void) {
  const bar = el('div', 'find-bar'); bar.hidden = true;
  bar.setAttribute('role', 'search'); bar.setAttribute('aria-label', 'Find in note');
  const input = el('input'); input.type = 'text'; input.placeholder = 'Find in note…'; input.autocomplete = 'off'; input.spellcheck = false;
  input.setAttribute('aria-label', 'Find in note');
  const count = el('span', 'find-count'); count.setAttribute('role', 'status');
  const previous = button('Previous match (Shift+Enter)', 'icon-button find-previous'), next = button('Next match (Enter)', 'icon-button find-next'), dismiss = button('Close find (Esc)');
  previous.append(icon('chevron')); next.append(icon('chevron')); dismiss.append(icon('close'));
  const row = el('div', 'find-row'), replaceRow = el('div', 'find-row'); replaceRow.hidden = true; replaceRow.id = 'find-replace';
  const more = button('Replace (Ctrl H)', 'icon-button find-more'); more.append(icon('edit')); more.setAttribute('aria-controls', replaceRow.id); more.setAttribute('aria-expanded', 'false');
  const replacement = el('input'); replacement.type = 'text'; replacement.placeholder = 'Replace with…'; replacement.autocomplete = 'off'; replacement.spellcheck = false;
  replacement.setAttribute('aria-label', 'Replace with');
  const replaceOne = button('Replace this match', 'text-button'), replaceAll = button('Replace all matches in this note', 'text-button');
  replaceOne.textContent = 'Replace'; replaceAll.textContent = 'All';
  row.append(icon('search'), input, count, previous, next, more, dismiss); replaceRow.append(icon('edit'), replacement, replaceOne, replaceAll);
  bar.append(row, replaceRow); panel.append(bar);

  let matches: Match[] = [], current = -1, anchor = 0;
  let timer: ReturnType<typeof setTimeout> | undefined;

  function collect(query: string): Match[] {
    const found: Match[] = [];
    if (!query) return found;
    const expression = pattern(query);
    let nodes: Text[] = [], block: Element | null = null;
    const flush = () => {
      const text = nodes.map(node => node.data).join('');
      let index = 0, start = 0;
      const locate = (offset: number, end: boolean): [Text, number] => {
        while (offset > start + nodes[index].length || (!end && offset === start + nodes[index].length)) start += nodes[index++].length;
        return [nodes[index], offset - start];
      };
      for (const match of text.matchAll(expression)) {
        const range = document.createRange();
        range.setStart(...locate(match.index, false)); range.setEnd(...locate(match.index + match[0].length, true));
        found.push(range);
      }
      nodes = [];
    };
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, { acceptNode: node => {
      if (!(node instanceof Element)) return !node.parentElement?.closest('.database-block') || node.parentElement.closest(records) ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT;
      return node.matches('figure, [hidden]') ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT;
    } });
    while (walker.nextNode()) {
      const node = walker.currentNode;
      if (node instanceof Text) {
        const owner = node.parentElement!.closest(blocks);
        if (owner !== block) { flush(); block = owner; }
        nodes.push(node);
      } else if (node.nodeName === 'BR') flush();
      else if ((node as Element).matches('.database-title, .database-cell')) {
        flush();
        const field = node as Field, value = field instanceof HTMLSelectElement ? field.selectedOptions[0]?.text ?? '' : field.value;
        if (value.search(expression) >= 0) found.push(field);
      }
    }
    flush();
    return found;
  }

  // Database cells and note links keep their text elsewhere, so replacing what is shown would not change them.
  const replaceable = (match?: Match): match is Range => match instanceof Range && !elementOf(match).closest('.database-block, .note-link') && !match.cloneContents().querySelector('.note-link');
  const elementOf = (match: Match) => match instanceof Range ? match.startContainer.parentElement! : match;

  function clearMarks() {
    CSS.highlights.delete('find-match'); CSS.highlights.delete('find-current');
    root.querySelectorAll('.is-find-match, .is-find-current, .is-find-open').forEach(item => item.classList.remove('is-find-match', 'is-find-current', 'is-find-open'));
  }

  function paint(scroll: boolean) {
    clearMarks();
    const match = matches[current];
    count.textContent = match ? `${current + 1} of ${matches.length}` : input.value.trim() ? 'No matches' : '';
    bar.classList.toggle('is-empty', !match && !!input.value.trim());
    previous.disabled = next.disabled = !match;
    replaceOne.disabled = !replaceable(match); replaceAll.disabled = !matches.some(replaceable);
    if (!match) return;
    CSS.highlights.set('find-match', new Highlight(...matches.filter(item => item instanceof Range)));
    for (const item of matches) if (!(item instanceof Range)) item.classList.add('is-find-match');
    if (match instanceof Range) { const highlight = new Highlight(match); highlight.priority = 1; CSS.highlights.set('find-current', highlight); }
    else match.classList.add('is-find-current');
    // A closed toggle shows its match only while it is the current one; its saved state stays closed.
    for (let toggle = elementOf(match).closest('.toggle'); toggle; toggle = toggle.parentElement!.closest('.toggle')) toggle.classList.add('is-find-open');
    if (scroll) reveal(match);
  }

  function reveal(match: Match) {
    const owner = elementOf(match), code = owner.closest('pre');
    if (code) {
      const box = code.getBoundingClientRect(), bounds = match.getBoundingClientRect();
      if (bounds.left < box.left + 24 || bounds.right > box.right - 24) code.scrollLeft += bounds.left - box.left - box.width / 3;
    } else if (!(match instanceof Range)) match.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    const area = scroller.getBoundingClientRect(), bounds = match.getBoundingClientRect();
    // The bar covers the top of the page.
    if (bounds.top < area.top + 64 || bounds.bottom > area.bottom - 24) scroller.scrollTop += bounds.top - area.top - area.height / 3;
  }

  function firstFromAnchor() {
    const offset = scroller.scrollTop - scroller.getBoundingClientRect().top;
    // Text in a closed toggle has no position of its own.
    const index = matches.findIndex(match => { const bounds = match.getBoundingClientRect(); return bounds.height > 0 && bounds.top + offset >= anchor; });
    return index < 0 ? 0 : index;
  }

  function search() { matches = collect(input.value.trim()); current = matches.length ? firstFromAnchor() : -1; paint(true); }

  function refresh() {
    clearTimeout(timer);
    timer = setTimeout(() => {
      const index = current;
      matches = collect(input.value.trim()); current = Math.min(Math.max(index, 0), matches.length - 1); paint(false);
    }, 120);
  }
  const observer = new MutationObserver(refresh);

  function step(offset: number) {
    if (!matches.length) return;
    current = (current + offset + matches.length) % matches.length; paint(true);
  }

  function showReplace(shown: boolean) { replaceRow.hidden = !shown; more.setAttribute('aria-expanded', String(shown)); }

  function replace(all: boolean) {
    matches = collect(input.value.trim());
    const chosen = all ? matches.filter(replaceable) : [matches[current]].filter(replaceable);
    const after = replaceRanges(chosen, replacement.value);
    if (!after) return;
    matches = collect(input.value.trim());
    // Go on after the new text, which may contain the searched word itself.
    const next = matches.findIndex(match => {
      const start = document.createRange(); if (match instanceof Range) start.setStart(match.startContainer, match.startOffset); else start.selectNode(match);
      return start.compareBoundaryPoints(Range.START_TO_START, after) >= 0;
    });
    current = matches.length ? Math.max(0, next) : -1; paint(true);
    if (all) notify(`Replaced ${chosen.length} ${chosen.length === 1 ? 'match' : 'matches'}. Undo in the note brings the text back.`);
  }

  function open(query?: string) {
    if (bar.hidden) {
      bar.hidden = false; anchor = scroller.scrollTop;
      observer.observe(root, { childList: true, characterData: true, subtree: true }); root.addEventListener('input', refresh);
    }
    if (query !== undefined) input.value = query;
    search();
  }

  function close(restoreFocus = false) {
    if (bar.hidden) return;
    const match = matches[current];
    bar.hidden = true; clearTimeout(timer); observer.disconnect(); root.removeEventListener('input', refresh);
    clearMarks(); matches = []; current = -1;
    if (!restoreFocus) return;
    if (match && !(match instanceof Range)) { match.focus(); return; }
    if (!match || !match.getClientRects().length || elementOf(match).closest('.database-block')) { focusEditor(); return; }
    // Continue writing where the match is.
    root.focus({ preventScroll: true });
    getSelection()?.collapse(match.endContainer, match.endOffset);
  }

  input.oninput = search;
  bar.onkeydown = event => {
    if (event.isComposing) return;
    if (event.key === 'Escape') { event.preventDefault(); close(true); }
    else if (event.key === 'Enter' && event.target === input) { event.preventDefault(); step(event.shiftKey ? -1 : 1); }
    else if (event.key === 'Enter' && event.target === replacement) { event.preventDefault(); replace(false); }
  };
  more.onclick = () => { showReplace(replaceRow.hidden !== false); (replaceRow.hidden ? input : replacement).focus(); };
  replaceOne.onclick = () => replace(false); replaceAll.onclick = () => replace(true);
  previous.onclick = () => step(-1); next.onclick = () => step(1); dismiss.onclick = () => close(true);

  return {
    /** Opens the bar with the selected text, or with the last search. */
    focus(withReplace = false) {
      if (withReplace) showReplace(true);
      const selection = getSelection(), selected = selection?.anchorNode && root.contains(selection.anchorNode) ? selection.toString().trim() : '';
      open(selected && selected.length <= 100 && !selected.includes('\n') ? selected : undefined);
      input.focus(); input.select();
    },
    /** Shows matches of a workspace search; the bar stays closed when only the name or folder matched. */
    show(query: string) {
      open(query);
      if (matches.length) { input.focus(); input.select(); } else close();
    },
    step(offset: number) { if (bar.hidden) this.focus(); else step(offset); },
    close,
  };
}
