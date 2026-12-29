import type { Store } from '../state/workspace';
import { button, el, modifierKey } from '../ui/dom';
import { icon } from '../ui/icons';
import { nameEmoji } from '../ui/emoji';
import { showMenu } from '../ui/menu';
import { animateOut } from '../ui/motion';

export function createTabs(container: HTMLElement, store: Store, open: (id: string) => void, focusNewNote: () => void, commitTitle: () => void) {
  let previousIds: string[] = [];
  const closing = new Set<string>();
  const closed: string[] = [];
  let dragged: string | null = null;
  container.setAttribute('role', 'tablist');
  container.setAttribute('aria-label', 'Open notes');

  async function close(id: string) {
    if (closing.has(id)) return;
    closing.add(id); commitTitle();
    const tab = Array.from(container.children).find(element => (element as HTMLElement).dataset.id === id) as HTMLElement | undefined;
    if (tab) await animateOut(tab);
    store.close(id); closing.delete(id); closed.push(id);
  }

  function closeAll(ids: string[]) {
    commitTitle();
    // The open note goes last, so closing many tabs loads at most one other note.
    const active = store.workspace.activeNoteId;
    for (const id of [...ids].sort((a, b) => Number(a === active) - Number(b === active))) { store.close(id); closed.push(id); }
  }

  const canReopen = (id: string) => store.workspace.nodes[id]?.type === 'note' && !store.workspace.openTabs.includes(id);
  function reopen() {
    for (let id = closed.pop(); id; id = closed.pop()) if (canReopen(id)) { open(id); return; }
  }

  const tabAt = (event: Event) => (event.target as Element).closest<HTMLElement>('.tab');
  // Without this, Windows starts scrolling when the middle button goes down over a long tab row.
  container.addEventListener('mousedown', event => { if (event.button === 1) event.preventDefault(); });
  container.addEventListener('auxclick', event => {
    const id = tabAt(event)?.dataset.id;
    if (event.button === 1 && id) { event.preventDefault(); void close(id); }
  });
  container.addEventListener('wheel', event => {
    if (!event.deltaY || event.ctrlKey || container.scrollWidth <= container.clientWidth) return;
    event.preventDefault(); container.scrollLeft += event.deltaY;
  }, { passive: false });
  container.addEventListener('contextmenu', event => {
    const tab = tabAt(event), id = tab?.dataset.id; if (!tab || !id) return;
    event.preventDefault();
    const ids = [...store.workspace.openTabs], others = ids.filter(item => item !== id), right = ids.slice(ids.indexOf(id) + 1);
    showMenu(event.clientX, event.clientY, [
      { label: 'Close', icon: 'close', hint: store.workspace.activeNoteId === id ? `${modifierKey} W` : undefined, action: () => void close(id) },
      { label: 'Close others', icon: 'close', disabled: !others.length, action: () => { open(id); closeAll(others); } },
      { label: 'Close to the right', icon: 'close', disabled: !right.length, action: () => { if (right.includes(store.workspace.activeNoteId ?? '')) open(id); closeAll(right); } },
      { label: 'Close all', icon: 'close', action: () => closeAll(ids) },
      { label: 'Reopen closed tab', icon: 'note', hint: `${modifierKey} Shift T`, separator: true, disabled: !closed.some(canReopen), action: reopen },
    ], tab.querySelector<HTMLElement>('.tab-control')!, 'Tab actions');
  });

  function dropIndex(event: DragEvent) {
    const others = Array.from(container.querySelectorAll<HTMLElement>('.tab')).filter(tab => tab.dataset.id !== dragged);
    const index = others.findIndex(tab => { const bounds = tab.getBoundingClientRect(); return event.clientX < bounds.left + bounds.width / 2; });
    return { others, index: index < 0 ? others.length : index };
  }
  const clearDrop = () => container.querySelectorAll('.is-drop-before, .is-drop-after').forEach(tab => tab.classList.remove('is-drop-before', 'is-drop-after'));
  container.addEventListener('dragstart', event => {
    const tab = tabAt(event); if (!tab?.dataset.id || !event.dataTransfer) return;
    dragged = tab.dataset.id; event.dataTransfer.effectAllowed = 'move'; event.dataTransfer.setData('application/x-noter-tab', dragged); tab.classList.add('is-dragged');
  });
  container.addEventListener('dragover', event => {
    if (!dragged) return;
    event.preventDefault(); event.dataTransfer!.dropEffect = 'move'; clearDrop();
    const { others, index } = dropIndex(event);
    if (others[index]) others[index].classList.add('is-drop-before'); else others[index - 1]?.classList.add('is-drop-after');
  });
  container.addEventListener('dragleave', event => { if (!container.contains(event.relatedTarget as Node | null)) clearDrop(); });
  container.addEventListener('drop', event => {
    if (!dragged) return;
    event.preventDefault(); const id = dragged, { index } = dropIndex(event); dragged = null; clearDrop(); store.moveTab(id, index);
  });
  container.addEventListener('dragend', () => { dragged = null; clearDrop(); container.querySelector('.is-dragged')?.classList.remove('is-dragged'); });

  container.addEventListener('keydown', event => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    const tabs = Array.from(container.querySelectorAll<HTMLButtonElement>('[role="tab"]'));
    const index = tabs.indexOf(document.activeElement as HTMLButtonElement);
    if (index < 0) return;
    event.preventDefault();
    const next = event.key === 'Home' ? 0 : event.key === 'End' ? tabs.length - 1 : (index + (event.key === 'ArrowRight' ? 1 : -1) + tabs.length) % tabs.length;
    const id = tabs[next].dataset.id!; open(id);
    container.querySelector<HTMLButtonElement>('[aria-selected="true"]')?.focus();
  });

  return {
    close,
    reopen,
    /** Opens the tab beside the current one, wrapping at the ends. */
    cycle(offset: number) {
      const { openTabs, activeNoteId } = store.workspace;
      if (openTabs.length) open(openTabs[(openTabs.indexOf(activeNoteId ?? '') + offset + openTabs.length) % openTabs.length]);
    },
    /** Opens a tab by position; a negative position counts from the end. */
    go(position: number) { const id = store.workspace.openTabs.at(position); if (id) open(id); },
    shift(offset: number) {
      const { openTabs, activeNoteId } = store.workspace, index = openTabs.indexOf(activeNoteId ?? '');
      if (index >= 0) store.moveTab(openTabs[index], Math.max(0, index + offset));
    },
    render() {
      const hadFocus = container.contains(document.activeElement);
      container.replaceChildren();
      const { openTabs, activeNoteId, nodes } = store.workspace;
      container.setAttribute('role', openTabs.length ? 'tablist' : 'group');
      for (const [index, id] of openTabs.entries()) {
        const note = nodes[id]; if (note?.type !== 'note') continue;
        const active = activeNoteId === id;
        const tab = el('div', `tab${active ? ' is-active' : ''}${previousIds.includes(id) ? '' : ' is-new'}`);
        tab.dataset.id = id; tab.draggable = true;
        const control = button(note.name, 'tab-control'); control.dataset.id = id;
        control.setAttribute('role', 'tab'); control.setAttribute('aria-selected', String(active));
        control.setAttribute('aria-posinset', String(index + 1)); control.setAttribute('aria-setsize', String(openTabs.length));
        control.setAttribute('aria-controls', 'note-panel'); control.tabIndex = active ? 0 : -1;
        if (!nameEmoji(note.name)) control.append(icon('note'));
        control.append(el('span', 'tab-label', note.name));
        control.onclick = () => open(id);
        const folder = store.path(id).join(' / '); if (folder) control.title = `${note.name}\n${folder}`;
        const dismiss = button(`Close ${note.name}`, 'tab-close'); dismiss.append(icon('close'));
        dismiss.onclick = () => void close(id); tab.append(control, dismiss); container.append(tab);
      }
      if (!openTabs.length) { const empty = el('span', 'tabs-empty', 'No open notes'); empty.setAttribute('role', 'status'); container.append(empty); }
      previousIds = [...openTabs];
      if (hadFocus) {
        const active = container.querySelector<HTMLButtonElement>('[aria-selected="true"]');
        if (active) active.focus(); else focusNewNote();
      }
      container.querySelector('.is-active')?.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'auto' });
    },
  };
}
