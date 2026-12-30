import type { Store } from '../state/workspace';
import type { WorkspaceNode } from '../types';
import { button, el, emptyState } from '../ui/dom';
import { icon } from '../ui/icons';
import { nameEmoji } from '../ui/emoji';

export interface TreeActions {
  open: (id: string) => void;
  menu: (node: WorkspaceNode, x: number, y: number, trigger: HTMLElement) => void;
  createNote: (parentId: string | null) => void;
  move: (id: string, parentId: string | null) => void;
}

export function createTree(container: HTMLElement, store: Store, actions: TreeActions) {
  container.setAttribute('role', 'tree');
  container.setAttribute('aria-label', 'Workspace files');
  let selectedFolder: string | null = null;
  let dragged: string | null = null, dropTarget: HTMLElement | null = null;
  let expandTimer: ReturnType<typeof setTimeout> | undefined;
  // The space below the last row belongs to the top level too.
  const area = container.parentElement!;

  function showTarget(element: HTMLElement | null) {
    if (element === dropTarget) return;
    clearTimeout(expandTimer);
    dropTarget?.classList.remove('is-drop-target'); element?.classList.add('is-drop-target'); dropTarget = element;
    const folder = element?.dataset.nodeId;
    if (folder && store.workspace.collapsedFolders.includes(folder)) expandTimer = setTimeout(() => store.toggleFolder(folder), 600);
  }
  function endDrag() { dragged = null; showTarget(null); }
  /** The folder under the pointer, null for the top level, or undefined when the dragged item cannot go there. */
  function destinationAt(target: Element): string | null | undefined {
    const node = dragged ? store.workspace.nodes[dragged] : undefined;
    if (!node) return undefined;
    let over = store.workspace.nodes[target.closest<HTMLElement>('.tree-node')?.dataset.nodeId ?? ''];
    if (over?.type === 'note') over = store.workspace.nodes[over.parentId ?? ''];
    for (let folder = over; folder; folder = store.workspace.nodes[folder.parentId ?? '']) if (folder.id === node.id) return undefined;
    const parentId = over?.id ?? null;
    return parentId === node.parentId ? undefined : parentId;
  }
  area.addEventListener('dragover', event => {
    if (!dragged) return;
    const parentId = destinationAt(event.target as Element);
    showTarget(parentId === undefined ? null : parentId ? container.querySelector<HTMLElement>(`.tree-node[data-node-id="${CSS.escape(parentId)}"]`) : area);
    if (parentId !== undefined) { event.preventDefault(); event.dataTransfer!.dropEffect = 'move'; }
  });
  area.addEventListener('dragleave', event => { if (!area.contains(event.relatedTarget as Node | null)) showTarget(null); });
  area.addEventListener('drop', event => {
    const id = dragged, parentId = destinationAt(event.target as Element);
    endDrag();
    if (id && parentId !== undefined) { event.preventDefault(); actions.move(id, parentId); }
  });

  function renderNode(id: string, depth: number): HTMLElement {
    const node = store.workspace.nodes[id];
    const group = el('div', 'tree-node'); group.dataset.nodeId = id;
    const row = el('div', `tree-row${node.type === 'folder' ? ' folder-row' : ''}`);
    row.style.setProperty('--depth', String(depth));
    const control = button(node.name, 'tree-control');
    control.dataset.id = id;
    control.setAttribute('role', 'treeitem');
    control.setAttribute('aria-level', String(depth + 1));
    const parent = node.parentId ? store.workspace.nodes[node.parentId] : undefined;
    const siblings = parent?.type === 'folder' ? parent.children : store.workspace.rootIds;
    control.setAttribute('aria-posinset', String(siblings.indexOf(id) + 1));
    control.setAttribute('aria-setsize', String(siblings.length));
    if (node.type === 'folder') {
      control.setAttribute('aria-expanded', String(!store.workspace.collapsedFolders.includes(id)));
      control.append(icon('chevron'));
      if (!nameEmoji(node.name)) control.append(icon('folder'));
    } else {
      control.setAttribute('aria-selected', String(store.workspace.activeNoteId === id));
      control.append(el('span', 'tree-spacer'));
      if (!nameEmoji(node.name)) control.append(icon('note'));
      row.classList.toggle('is-active', store.workspace.activeNoteId === id);
    }
    const label = el('span', 'tree-label'), emoji = nameEmoji(node.name);
    // The emoji takes an icon's width so every name starts at the same place.
    if (emoji) label.append(el('span', 'tree-emoji', emoji), node.name.trimStart().slice(emoji.length)); else label.textContent = node.name;
    control.append(label);
    control.onclick = () => {
      if (node.type === 'folder') { selectedFolder = id; store.toggleFolder(id); }
      else { selectedFolder = node.parentId; actions.open(id); }
    };
    const more = button(`Actions for ${node.name}`, 'tree-more'); more.append(icon('more'));
    more.onclick = () => {
      selectedFolder = node.type === 'folder' ? node.id : node.parentId;
      const bounds = more.getBoundingClientRect(); actions.menu(node, bounds.right + 4, bounds.top, more);
    };
    row.oncontextmenu = event => {
      event.preventDefault(); selectedFolder = node.type === 'folder' ? node.id : node.parentId;
      actions.menu(node, event.clientX, event.clientY, control);
    };
    row.draggable = true;
    row.ondragstart = event => {
      dragged = id; event.dataTransfer!.effectAllowed = 'move'; event.dataTransfer!.setData('application/x-noter-node', id);
      row.classList.add('is-dragged');
    };
    row.ondragend = () => { row.classList.remove('is-dragged'); endDrag(); };
    row.append(control, more); group.append(row);
    if (node.type === 'folder') {
      const wrapper = el('div', 'folder-children'); wrapper.dataset.folderId = id;
      const inner = el('div', 'folder-children-inner'); inner.setAttribute('role', 'group');
      node.children.forEach(child => inner.append(renderNode(child, depth + 1)));
      if (!node.children.length) {
        const empty = button('Create a note in this folder', 'empty-folder');
        empty.textContent = 'A little space to fill';
        empty.setAttribute('aria-label', `A little space to fill; create a note in ${node.name}`);
        empty.style.setProperty('--depth', String(depth + 1));
        empty.onclick = () => actions.createNote(id); inner.append(empty);
      }
      wrapper.append(inner); group.append(wrapper);
    }
    return group;
  }

  function folderState() {
    container.querySelectorAll<HTMLElement>('[data-folder-id]').forEach(wrapper => {
      const collapsed = store.workspace.collapsedFolders.includes(wrapper.dataset.folderId!);
      wrapper.classList.toggle('is-collapsed', collapsed);
      wrapper.inert = collapsed;
      wrapper.parentElement?.querySelector('.tree-control')?.setAttribute('aria-expanded', String(!collapsed));
    });
  }

  function reveal() {
    folderState();
    // A folder that just opened has its full height only after its animation.
    void Promise.allSettled(container.getAnimations({ subtree: true }).map(animation => animation.finished)).then(() => {
      const row = container.querySelector<HTMLElement>('.tree-row.is-active');
      if (!row || row.closest('.is-collapsed')) return;
      const area = container.parentElement!.getBoundingClientRect(), bounds = row.getBoundingClientRect();
      row.scrollIntoView({ block: bounds.bottom <= area.top || bounds.top >= area.bottom ? 'center' : 'nearest' });
    });
  }

  container.addEventListener('keydown', event => {
    const target = event.target as HTMLElement;
    if (!target.classList.contains('tree-control')) return;
    const controls = Array.from(container.querySelectorAll<HTMLButtonElement>('.tree-control')).filter(control => !control.closest('.is-collapsed'));
    const index = controls.indexOf(target as HTMLButtonElement);
    const id = target.dataset.id!;
    const node = store.workspace.nodes[id];
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault(); controls[Math.max(0, Math.min(controls.length - 1, index + (event.key === 'ArrowDown' ? 1 : -1)))]?.focus();
    } else if (event.key === 'ArrowRight' && node.type === 'folder') {
      event.preventDefault();
      if (store.workspace.collapsedFolders.includes(id)) store.toggleFolder(id); else if (node.children.length) controls[index + 1]?.focus();
    } else if (event.key === 'ArrowLeft') {
      event.preventDefault();
      if (node.type === 'folder' && !store.workspace.collapsedFolders.includes(id)) store.toggleFolder(id);
      else if (node.parentId) controls.find(control => control.dataset.id === node.parentId)?.focus();
    } else if (event.key === 'Home' || event.key === 'End') {
      event.preventDefault(); controls[event.key === 'Home' ? 0 : controls.length - 1]?.focus();
    }
  });

  return {
    render() {
      const focusedId = container.contains(document.activeElement) ? (document.activeElement as HTMLElement).dataset.id : undefined;
      if (store.workspace.rootIds.length) container.setAttribute('role', 'tree'); else container.removeAttribute('role');
      container.replaceChildren();
      store.workspace.rootIds.forEach(id => container.append(renderNode(id, 0)));
      if (!store.workspace.rootIds.length) {
        const empty = emptyState('A fresh beginning', 'Your first note is just one thought away.');
        const create = button('Create your first note', 'text-button'); create.textContent = 'Create your first note';
        create.append(icon('arrow')); create.onclick = () => actions.createNote(null); empty.append(create); container.append(empty);
      }
      folderState();
      if (focusedId) {
        const restored = Array.from(container.querySelectorAll<HTMLButtonElement>('[data-id]')).find(control => control.dataset.id === focusedId);
        const fallback = container.querySelector<HTMLButtonElement>('.tree-row.is-active .tree-control') ?? container.querySelector<HTMLButtonElement>('.tree-control, .text-button');
        (restored ?? fallback)?.focus();
      }
    },
    folderState,
    reveal,
    activeState() {
      container.querySelectorAll<HTMLButtonElement>('.tree-control').forEach(control => {
        if (store.workspace.nodes[control.dataset.id!]?.type !== 'note') return;
        const active = store.workspace.activeNoteId === control.dataset.id;
        control.setAttribute('aria-selected', String(active)); control.parentElement?.classList.toggle('is-active', active);
      });
    },
    get destination() {
      if (selectedFolder && store.workspace.nodes[selectedFolder]?.type === 'folder') return selectedFolder;
      return store.activeNote?.parentId ?? null;
    },
    reset() { selectedFolder = null; },
  };
}
