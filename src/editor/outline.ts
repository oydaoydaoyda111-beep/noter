import { el } from '../ui/dom';

/** Lists the headings of the open note and marks the one being read. */
export function createOutline(panel: HTMLElement, root: HTMLElement, scroller: HTMLElement) {
  const list = el('div', 'outline-list'), empty = el('p', 'outline-empty', 'Headings in this note appear here.');
  panel.append(el('h2', 'outline-title', 'Outline'), list, empty);
  let headings: HTMLElement[] = [], shown = '', held = 0;
  let timer: ReturnType<typeof setTimeout> | undefined;

  function mark(current?: number) {
    if (current === undefined) {
      if (performance.now() < held) return;
      const top = scroller.getBoundingClientRect().top + 100;
      current = Math.max(0, headings.filter(heading => heading.getBoundingClientRect().top <= top).length - 1);
    }
    Array.from(list.children).forEach((item, index) => {
      if (index === current) item.setAttribute('aria-current', 'true'); else item.removeAttribute('aria-current');
    });
    list.children[current]?.scrollIntoView({ block: 'nearest' });
  }

  function go(index: number) {
    const heading = headings[index]; if (!heading) return;
    // A heading near the end cannot reach the top of the page, so the chosen one stays marked.
    held = performance.now() + 200;
    scroller.scrollTop += heading.getBoundingClientRect().top - scroller.getBoundingClientRect().top - 24;
    root.focus({ preventScroll: true }); getSelection()?.collapse(heading, 0);
    mark(index);
  }

  function render() {
    // While Finance is shown no heading has a position; the list is made again when the note returns.
    if (panel.hidden || !root.getClientRects().length) return;
    headings = Array.from(root.querySelectorAll<HTMLElement>('h1, h2, h3'))
      .filter(heading => !heading.closest('.database-block') && heading.getClientRects().length && heading.textContent!.replace(/\u200b/g, '').trim());
    const entries = headings.map(heading => ({ level: Number(heading.tagName[1]), text: heading.textContent!.replace(/\u200b/g, '').trim() }));
    const key = JSON.stringify(entries);
    if (key !== shown) {
      shown = key;
      const base = Math.min(...entries.map(entry => entry.level));
      list.replaceChildren(...entries.map(({ level, text }, index) => {
        const item = el('button', 'outline-item', text); item.type = 'button'; item.title = text;
        item.style.setProperty('--level', String(level - base)); item.onclick = () => go(index); return item;
      }));
      empty.hidden = !!entries.length;
    }
    mark();
  }

  const observer = new MutationObserver(() => { clearTimeout(timer); timer = setTimeout(render, 150); });
  const onScroll = () => mark();
  return {
    refresh: render,
    show(open: boolean) {
      panel.hidden = !open; observer.disconnect(); clearTimeout(timer); scroller.removeEventListener('scroll', onScroll);
      if (!open) return;
      observer.observe(root, { childList: true, characterData: true, subtree: true, attributes: true, attributeFilter: ['data-open'] });
      scroller.addEventListener('scroll', onScroll, { passive: true }); render();
    },
  };
}
