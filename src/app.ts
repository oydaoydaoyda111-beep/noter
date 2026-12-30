import { readWorkspaceSnapshot, adoptWorkspaceSnapshot, workspaceChanged, financeChanged, flushFiles, chooseFolder, readDocument, writeDocument, readLastSection, saveLastSection, preserveWorkspaceEdits, readViewState, saveViewState, readClipboardText, pruneBackups, deletedNotes } from './desktop/platform';
import { missingFilesNotice } from './desktop/startup';
import { listen } from '@tauri-apps/api/event';
import { getCurrentWindow } from '@tauri-apps/api/window';
import { createStore } from './state/workspace';
import { backlinks, fileResolver, notePath as pathOf, noteResolver } from './state/links';
import { applyView, storage, validateWorkspace } from './storage/storage';
import { createEditor } from './editor/editor';
import { createOutline } from './editor/outline';
import { createTree } from './tree/tree';
import { createTabs } from './tabs/tabs';
import { createSearch } from './search/search';
import { createQuickOpen } from './search/quick';
import { createFind } from './search/find';
import { applySettings, openSettings } from './settings/settings';
import { openDeletedNotes } from './settings/deleted';
import { askDialog } from './ui/dialog';
import { showMenu, type MenuItem } from './ui/menu';
import { openShortcuts } from './ui/shortcuts';
import { animateDocument } from './ui/motion';
import { icon } from './ui/icons';
import { el, modifierKey, problemText } from './ui/dom';
import type { Note, WorkspaceNode } from './types';
import type { NoteLinks } from './editor/links';
import { createFinance } from './finance/finance';

export async function startApp(mount: HTMLElement) {
  const loaded = await storage.load();
  loaded.workspace.collapsedFolders = Object.values(loaded.workspace.nodes).filter(node => node.type === 'folder').map(node => node.id);
  const store = createStore(loaded.workspace);
  mount.innerHTML = `
    <div class="app-shell">
      <aside class="sidebar" aria-label="Workspace navigation">
        <div class="workspace-header">
          <div class="brand-mark" aria-hidden="true"><span>n</span></div>
          <div class="brand-copy"><span class="brand-name">noter<span class="brand-period">.</span></span></div>
        </div>
        <nav class="workspace-sections" aria-label="Workspace sections"><button id="notes-section" type="button" aria-pressed="true">Notes</button><button id="finance-section" type="button" aria-pressed="false">Finance</button></nav>
        <div class="create-actions">
          <button class="new-note-button" id="new-note" type="button"><span>New note</span><kbd class="new-note-key"></kbd></button>
          <button class="new-folder-button icon-button" id="new-folder" type="button" title="New folder" aria-label="New folder"></button>
        </div>
        <div class="search-field">
          <input id="search" type="search" placeholder="Search anything…" aria-label="Search all notes" autocomplete="off" spellcheck="false" />
          <kbd class="search-key"></kbd>
          <button id="clear-search" class="icon-button" type="button" aria-label="Clear search" title="Clear search" hidden></button>
        </div>
        <div id="search-filters" class="search-filters" role="group" aria-label="Search in"></div>
        <div class="tree-heading"><h2 id="tree-label">Workspace</h2><div class="tree-actions"><button id="collapse-folders" class="icon-button" type="button" title="Collapse all folders" aria-label="Collapse all folders"></button><button id="expand-folders" class="icon-button" type="button" title="Expand all folders" aria-label="Expand all folders"></button><span id="note-count"></span></div></div>
        <div class="sidebar-files"><nav id="file-tree"></nav><div id="search-results" aria-label="Search results" hidden></div></div>
        <div class="sidebar-bottom">
          <button id="settings" class="settings-button" type="button"><span>Settings</span></button>
          <button id="shortcuts" class="icon-button" type="button" title="Keyboard shortcuts (F1)" aria-label="Keyboard shortcuts" aria-keyshortcuts="F1"></button>
        </div>
        <div id="sidebar-resize" class="sidebar-resize" role="separator" tabindex="0" aria-orientation="vertical" aria-label="Resize sidebar" title="Drag to resize, double-click to reset"></div>
      </aside>
      <main class="workspace">
        <div class="tab-bar"><button id="toggle-sidebar" class="icon-button" type="button"></button><div id="tabs" class="tabs"></div><div class="tab-bar-actions"><button id="writing-view" class="icon-button" type="button"></button><button id="quick-open" class="icon-button" type="button"></button></div></div>
        <section id="finance-panel" class="finance-panel" aria-label="Finance workspace" hidden></section>
        <section id="note-panel" class="note-panel" role="tabpanel" aria-label="Active note">
          <div class="workspace-topline">
            <div id="breadcrumb" class="breadcrumb" aria-label="Note location"></div>
            <div class="editor-actions"><div id="format-toolbar" class="format-toolbar" role="toolbar" aria-label="Text formatting"></div><span class="toolbar-divider"></span><button id="toggle-outline" class="icon-button" type="button" aria-label="Outline" aria-controls="outline"></button><button id="note-actions" class="icon-button" type="button" aria-label="Note actions" title="Note actions"></button></div>
          </div>
          <div id="editor-scroll" class="editor-scroll">
            <article id="document" class="document">
              <input id="note-title" class="note-title" type="text" aria-label="Note title" placeholder="Untitled" maxlength="120" autocomplete="off" spellcheck="false" />
              <div id="editor" class="editor"></div>
              <section id="backlinks" class="backlinks" aria-label="Notes linking here" hidden></section>
              <div class="document-end" aria-hidden="true"><span></span><span class="end-dot"></span><span></span></div>
            </article>
          </div>
          <aside id="outline" class="outline" aria-label="Outline" hidden></aside>
        </section>
        <div id="workspace-empty" class="workspace-empty" hidden>
          <div class="empty-illustration" aria-hidden="true"><div class="empty-paper back"></div><div class="empty-paper front"><span></span><span></span><span></span></div></div>
          <h1>Every thought starts somewhere.</h1>
          <p>Open a note from your workspace,<br />or give a new idea a page of its own.</p>
          <button id="empty-create" class="button-primary" type="button">Create a note</button>
          <section id="recent-notes" class="recent-notes" aria-label="Recently edited notes" hidden></section>
        </div>
        <footer class="status-bar"><div id="document-stats"></div><div class="status-right"><span class="format-caption">Markdown</span><span class="status-separator"></span><span id="save-status" class="save-status" role="status" aria-live="polite"><span class="save-dot"></span><span id="save-label">Saved to folder</span></span></div></footer>
      </main>
    </div>
    <div id="notification" class="notification" role="status" aria-live="polite" hidden></div>
    <div id="storage-warning" class="storage-warning" role="alert" hidden></div>`;

  const get = <T extends HTMLElement = HTMLElement>(id: string) => mount.querySelector<T>(`#${id}`)!;
  const title = get<HTMLInputElement>('note-title');
  const editorRoot = get('editor');
  const documentPage = get('document');
  const panel = get('note-panel');
  const scroller = get('editor-scroll');
  const noteMenuButton = get<HTMLButtonElement>('note-actions');
  const saveStatus = get('save-status');
  const warning = get('storage-warning');
  function applicationSettings() { openSettings(store, finance.accounts(), { reload: reloadFiles, chooseFolder: switchFolder, showDeleted, exportNotes, importNotes }); }
  const finance = createFinance(get('finance-panel'), () => store.workspace.settings, applicationSettings, name => store.configure({ financeDefaultAccount: name }));
  let showingFinance = false;
  function section(isFinance: boolean) {
    commitTitle(); showingFinance = isFinance;
    get('notes-section').setAttribute('aria-pressed', String(!isFinance));
    get('finance-section').setAttribute('aria-pressed', String(isFinance));
    if (isFinance) finance.show(); else finance.hide();
    renderNote();
    if (isFinance) document.title = 'Finance — Noter';
    void saveLastSection(isFinance ? 'finance' : 'notes').catch(() => { /* Navigation still works if device preferences cannot be saved. */ });
  }
  get('notes-section').onclick = () => section(false);
  get('finance-section').onclick = () => section(true);
  const mod = modifierKey, ariaMod = modifierKey === '⌘' ? 'Meta' : 'Control';
  let saveTimer: ReturnType<typeof setTimeout> | undefined;
  let toastTimer: ReturnType<typeof setTimeout> | undefined;
  let shownNoteId: string | null = null;
  let changedSinceLoad = false;
  const scrollPositions = new Map<string, number>();

  function notify(message: string, undo?: () => void) {
    const notification = get('notification'); notification.textContent = message; notification.hidden = false;
    if (undo) {
      const control = el('button', 'text-button', 'Undo'); control.type = 'button';
      control.onclick = () => { notification.hidden = true; undo(); }; notification.append(control);
    }
    clearTimeout(toastTimer); toastTimer = setTimeout(() => { notification.hidden = true; }, undo ? 7000 : 2400);
  }

  let editVersion = 0, unsaved = false, applyingDisk = false, polling = false, checkingFiles = false;
  async function saveNow() {
    clearTimeout(saveTimer);
    if (loaded.warning && !changedSinceLoad) return false;
    if (!unsaved) return true;
    const version = editVersion;
    try {
      const success = await storage.save(store.workspace);
      if (version === editVersion) {
        unsaved = !success;
        saveStatus.dataset.state = success ? 'saved' : 'error';
        get('save-label').textContent = success ? 'Saved to folder' : 'Couldn’t save';
        if (!success) { warning.textContent = 'Your changes are still in memory. Storage is unavailable or full; keep Noter open until you can save.'; warning.hidden = false; }
        else { loaded.warning = undefined; warning.hidden = true; }
      }
      return success;
    } catch (error) {
      unsaved = true; saveStatus.dataset.state = 'error'; get('save-label').textContent = 'Couldn’t save';
      warning.replaceChildren(el('span', '', problemText(error)));
      const reload = el('button', 'button-secondary', 'Review synced changes'); reload.onclick = () => void reloadFiles(); warning.append(reload);
      warning.hidden = false;
      // A full disk or unplugged drive can recover; a conflict needs the user's choice.
      if (!String(error).includes('SYNC_CONFLICT')) saveTimer = setTimeout(saveNow, 15000);
      return false;
    }
  }

  function scheduleSave() {
    clearTimeout(saveTimer);
    saveStatus.dataset.state = 'pending'; get('save-label').textContent = 'Saving…';
    saveTimer = setTimeout(saveNow, store.workspace.settings.autosaveDelay);
  }

  function commitTitle() {
    if (shownNoteId && store.workspace.nodes[shownNoteId] && title.value.trim() && title.value.trim() !== store.workspace.nodes[shownNoteId].name) store.rename(shownNoteId, title.value);
  }

  function open(id: string) { section(false); store.open(id); }

  const notePath = (id: string) => pathOf(store.workspace.nodes, id);
  const allNotes = () => Object.values(store.workspace.nodes).filter((node): node is Note => node.type === 'note');
  let resolver: ReturnType<typeof noteResolver> | null = null;
  const resolveNote = (target: string) => (resolver ??= noteResolver(store.workspace.nodes))(target)?.id ?? null;
  let files: ReturnType<typeof fileResolver> | null = null;
  const resolveFile = (address: string) => store.activeNote ? (files ??= fileResolver(store.workspace.nodes))(store.activeNote.id, address) : null;
  const noteLinks: NoteLinks = {
    search(query) {
      const needle = query.toLowerCase();
      const notes = allNotes().filter(note => note.id !== store.activeNote?.id);
      const names = new Map<string, number>();
      for (const note of notes) names.set(note.name.toLowerCase(), (names.get(note.name.toLowerCase()) ?? 0) + 1);
      return notes.map(note => ({ note, rank: note.name.toLowerCase().startsWith(needle) ? 0 : note.name.toLowerCase().includes(needle) ? 1 : 2 }))
        .filter(entry => entry.rank < 2).sort((a, b) => a.rank - b.rank || a.note.name.localeCompare(b.note.name)).slice(0, 8)
        .map(({ note }) => ({ target: (names.get(note.name.toLowerCase()) ?? 0) > 1 ? notePath(note.id) : note.name, name: note.name, detail: store.path(note.id).join(' / ') || 'Workspace' }));
    },
    resolve: (target, file) => file ? resolveFile(target) : resolveNote(target),
    open(target, file) {
      const id = file ? resolveFile(target) : resolveNote(target);
      if (id) { open(id); return; }
      if (file) { notify('This note is not in the workspace.'); return; }
      const name = target.split('#')[0].split('/').pop()?.trim();
      if (name) { section(false); store.create('note', name, null); }
    },
  };

  function renderBacklinks() {
    const container = get('backlinks');
    const note = store.activeNote;
    container.replaceChildren();
    const sources = note ? backlinks(store.workspace.nodes, note.id) : [];
    container.hidden = !sources.length;
    if (!sources.length) return;
    container.append(el('h2', 'backlinks-title', `Linked from ${sources.length} ${sources.length === 1 ? 'note' : 'notes'}`));
    for (const source of sources) {
      const item = el('button', 'backlink'); item.type = 'button';
      item.append(el('span', 'backlink-name', source.name), el('span', 'backlink-context', source.context.length > 160 ? `${source.context.slice(0, 160)}…` : source.context));
      item.onclick = () => open(source.id);
      container.append(item);
    }
  }
  let statsTimer: ReturnType<typeof setTimeout> | undefined;
  let backlinkTimer: ReturnType<typeof setTimeout> | undefined;
  const scheduleBacklinks = (wait = 400) => { clearTimeout(backlinkTimer); backlinkTimer = setTimeout(renderBacklinks, wait); };

  let creatingNote = false;
  async function createNote(parentId: string | null) {
    if (creatingNote) return;
    creatingNote = true;
    try {
      commitTitle();
      const parent = parentId ? store.workspace.nodes[parentId]?.name : null;
      const answer = await askDialog({
        title: 'Create a note',
        description: parent ? `Add a new note inside ${parent}.` : 'Give your next idea a name.',
        fields: [{ name: 'name', label: 'Note name', placeholder: 'What’s on your mind?' }],
        submit: 'Create note', nameEmoji: true,
      });
      if (!answer) return;
      section(false);
      store.create('note', answer.name, parentId);
      editor.focus();
    } finally {
      creatingNote = false;
    }
  }

  async function createFolder(parentId: string | null) {
    const parent = parentId ? store.workspace.nodes[parentId]?.name : null;
    const answer = await askDialog({ title: 'A home for your notes', description: parent ? `Create a folder inside ${parent}.` : 'Create a folder in your workspace.', fields: [{ name: 'name', label: 'Folder name', placeholder: 'A new collection' }], submit: 'Create folder', nameEmoji: true });
    if (answer) store.create('folder', answer.name, parentId);
  }

  async function rename(node: WorkspaceNode) {
    const answer = await askDialog({ title: `Rename ${node.type}`, fields: [{ name: 'name', label: node.type === 'note' ? 'Note title' : 'Folder name', value: node.name }], submit: 'Rename', nameEmoji: true });
    if (answer) store.rename(node.id, answer.name);
  }

  async function remove(node: WorkspaceNode) {
    const confirmed = await askDialog({
      title: `Delete “${node.name}”?`,
      description: node.type === 'folder' ? 'This folder will be removed. You can restore its notes for 30 days from Settings → Workspace → Recently deleted.' : 'You can restore this note for 30 days from Settings → Workspace → Recently deleted.',
      submit: `Delete ${node.type}`, danger: true,
    });
    if (confirmed) { store.remove(node.id); saveNow(); }
  }

  async function showDeleted() {
    commitTitle();
    if (!await saveNow()) throw new Error('Save your changes before restoring notes.');
    openDeletedNotes(await deletedNotes(), deleted => {
      section(false);
      const node = store.create('note', deleted.name, deleted.parentId, deleted.markdown);
      void saveNow();
      return notePath(node.id).split('/').join(' / ');
    });
  }

  function moveTargets(node: WorkspaceNode) {
    const folders = Object.values(store.workspace.nodes).filter(item => item.type === 'folder' && item.id !== node.id)
      .filter(item => { for (let parent = item.parentId; parent; parent = store.workspace.nodes[parent].parentId) if (parent === node.id) return false; return true; })
      .map(item => ({ value: item.id, label: notePath(item.id).split('/').join(' / ') })).sort((a, b) => a.label.localeCompare(b.label));
    return [{ value: '', label: 'Personal workspace (top level)' }, ...folders];
  }

  async function move(node: WorkspaceNode) {
    commitTitle();
    const answer = await askDialog({ title: `Move “${node.name}”`, fields: [{ name: 'folder', label: 'Move to', value: node.parentId ?? '', options: moveTargets(node) }], submit: 'Move' });
    if (answer) { store.move(node.id, answer.folder || null); void saveNow(); }
  }

  function moveDragged(id: string, parentId: string | null) {
    commitTitle();
    const { name, parentId: previous } = store.workspace.nodes[id];
    store.move(id, parentId); void saveNow();
    notify(`Moved “${name}” to ${parentId ? store.workspace.nodes[parentId].name : 'the top level'}`, () => {
      const node = store.workspace.nodes[id];
      if (!node || (previous && !store.workspace.nodes[previous])) { notify('This move can no longer be undone.'); return; }
      store.move(id, previous);
      if (node.name !== name) store.rename(id, name);
      void saveNow();
    });
  }

  function nodeMenu(node: WorkspaceNode, x: number, y: number, trigger: HTMLElement, first: MenuItem[] = []) {
    const items: MenuItem[] = node.type === 'folder'
      ? [{ label: 'New note inside', icon: 'plus', action: () => createNote(node.id) }, { label: 'New folder inside', icon: 'folderPlus', action: () => void createFolder(node.id) }]
      : [{ label: 'Open note', icon: 'note', action: () => open(node.id) }];
    items.push({ label: 'Rename', icon: 'edit', action: () => void rename(node) }, { label: 'Move to…', icon: 'folder', disabled: moveTargets(node).length < 2, action: () => void move(node) }, { label: 'Delete', icon: 'trash', action: () => void remove(node), danger: true });
    showMenu(x, y, [...first, ...items], trigger);
  }

  const editor = createEditor(editorRoot, get('format-toolbar'), markdown => {
    if (store.activeNote) store.edit(store.activeNote.id, markdown);
  }, () => store.activeNote ? store.path(store.activeNote.id).length : 0, noteLinks);
  const tree = createTree(get('file-tree'), store, { open, menu: nodeMenu, createNote, move: moveDragged });
  const tabs = createTabs(get('tabs'), store, open, () => get('new-note').focus(), commitTitle);
  const search = createSearch(get<HTMLInputElement>('search'), get<HTMLButtonElement>('clear-search'), get('search-results'), get('file-tree'), get('tree-label'), get('search-filters'), store, (id, query) => { open(id); find.show(query); }, tree.reveal);
  const find = createFind(panel, editorRoot, scroller, () => editor.focus(), editor.replace, message => notify(message));
  const quickOpen = createQuickOpen(store, open);

  const shell = mount.querySelector<HTMLElement>('.app-shell')!, writingButton = get<HTMLButtonElement>('writing-view');
  function setWriting(on: boolean) {
    if (shell.classList.contains('is-writing') === on) return;
    shell.classList.toggle('is-writing', on); writingButton.setAttribute('aria-pressed', String(on));
    writingButton.setAttribute('aria-label', on ? 'Exit writing view' : 'Enter writing view');
    writingButton.title = `${on ? 'Exit' : 'Enter'} writing view (${mod} .)`;
    // Menus and handles placed over the page follow window resizes, and the page has just moved like one.
    window.dispatchEvent(new Event('resize'));
    if (!on) return;
    if (document.activeElement !== title) editor.focus();
    notify(`Writing view. Press ${mod} . to bring everything back.`);
  }

  const sidebarHandle = get('sidebar-resize'), sidebarButton = get<HTMLButtonElement>('toggle-sidebar');
  let sidebarWidth = 300, sidebarHidden = false;
  // Finance has no tab bar, so nothing there could bring a hidden sidebar back.
  const applySidebar = () => shell.classList.toggle('is-sidebar-hidden', sidebarHidden && !showingFinance);
  function setSidebar(width: number, hidden: boolean) {
    sidebarWidth = Math.round(Math.min(480, Math.max(240, width))); sidebarHidden = hidden;
    mount.style.setProperty('--sidebar-width', `${sidebarWidth}px`); applySidebar();
    sidebarHandle.setAttribute('aria-valuemin', '240'); sidebarHandle.setAttribute('aria-valuemax', '480'); sidebarHandle.setAttribute('aria-valuenow', String(sidebarWidth));
    const label = hidden ? 'Show sidebar' : 'Hide sidebar';
    sidebarButton.setAttribute('aria-label', label); sidebarButton.title = `${label} (${mod} \\)`; sidebarButton.setAttribute('aria-expanded', String(!hidden));
    window.dispatchEvent(new Event('resize'));
  }
  function toggleSidebar(hidden: boolean) {
    if (hidden === sidebarHidden) return;
    if (hidden && shell.querySelector('.sidebar')!.contains(document.activeElement)) sidebarButton.focus();
    setSidebar(sidebarWidth, hidden); persistView();
  }
  const searchNotes = () => { setWriting(false); toggleSidebar(false); search.focus(); };
  sidebarHandle.onpointerdown = event => {
    if (event.button !== 0) return;
    event.preventDefault(); const start = event.clientX, width = sidebarHandle.parentElement!.offsetWidth;
    sidebarHandle.setPointerCapture(event.pointerId);
    sidebarHandle.onpointermove = move => setSidebar(width + move.clientX - start, false);
    sidebarHandle.onlostpointercapture = () => { sidebarHandle.onpointermove = null; sidebarHandle.onlostpointercapture = null; persistView(); };
  };
  sidebarHandle.ondblclick = () => { setSidebar(300, false); persistView(); };
  sidebarHandle.onkeydown = event => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    setSidebar(event.key === 'Home' ? 240 : event.key === 'End' ? 480 : sidebarWidth + (event.key === 'ArrowLeft' ? -20 : 20), false); persistView();
  };

  const outline = createOutline(get('outline'), editorRoot, scroller), outlineButton = get<HTMLButtonElement>('toggle-outline');
  let outlineOpen = false;
  function setOutline(open: boolean) {
    outlineOpen = open; panel.classList.toggle('has-outline', open); outline.show(open);
    outlineButton.setAttribute('aria-expanded', String(open)); window.dispatchEvent(new Event('resize'));
  }
  const toggleOutline = () => { setOutline(!outlineOpen); persistView(); };

  let selectionCounted = false;
  document.addEventListener('selectionchange', () => {
    if (!selectionCounted && getSelection()?.isCollapsed !== false) return;
    clearTimeout(statsTimer); statsTimer = setTimeout(updateStats, 150);
  });

  function updateStats() {
    const walker = document.createTreeWalker(editorRoot, NodeFilter.SHOW_TEXT, { acceptNode: node => node.parentElement?.closest('.database-block') ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT });
    const parts: string[] = [];
    while (walker.nextNode()) parts.push(walker.currentNode.textContent ?? '');
    const text = parts.join('').replace(/\u200b/g, '').trim();
    const words = text ? text.split(/\s+/).length : 0;
    const stats = get('document-stats');
    stats.replaceChildren();
    document.querySelector<HTMLElement>('.format-caption')!.hidden = !store.activeNote;
    const selection = getSelection();
    const selected = store.activeNote && selection?.anchorNode && editorRoot.contains(selection.anchorNode) && editorRoot.contains(selection.focusNode) ? selection.toString().replace(/\u200b/g, '').trim() : '';
    selectionCounted = !!selected;
    if (selected) { const count = selected.split(/\s+/).length; stats.textContent = `${count.toLocaleString()} of ${words.toLocaleString()} ${words === 1 ? 'word' : 'words'} selected`; return; }
    if (store.activeNote && !text && editorRoot.querySelector('.database-block')) return;
    if (store.activeNote) stats.append(el('span', '', `${words.toLocaleString()} ${words === 1 ? 'word' : 'words'}`), el('span', 'stats-dot', '·'), el('span', 'character-count', `${text.length.toLocaleString()} ${text.length === 1 ? 'character' : 'characters'}`));
    else stats.textContent = `${Object.values(store.workspace.nodes).filter(node => node.type === 'note').length} notes in your workspace`;
  }

  function showFolder(id: string) {
    toggleSidebar(false);
    search.reset();
    for (let folder: string | null = id; folder; folder = store.workspace.nodes[folder].parentId) if (store.workspace.collapsedFolders.includes(folder)) store.toggleFolder(folder);
    get('file-tree').querySelector<HTMLElement>(`.tree-control[data-id="${CSS.escape(id)}"]`)?.focus();
  }

  function renderRecent() {
    const recent = store.activeNote ? [] : allNotes().sort((a, b) => b.updatedAt - a.updatedAt).slice(0, 5), container = get('recent-notes');
    container.hidden = !recent.length; container.replaceChildren(el('h2', '', 'Recently edited'));
    for (const note of recent) {
      const item = el('button', 'recent-note'); item.type = 'button'; item.onclick = () => open(note.id);
      item.append(el('span', 'recent-name', note.name), el('span', 'recent-path', store.path(note.id).join(' / '))); container.append(item);
    }
  }

  function renderNote() {
    const note = store.activeNote;
    applySidebar();
    writingButton.hidden = showingFinance || !note;
    if (writingButton.hidden) setWriting(false);
    panel.hidden = showingFinance || !note; get('workspace-empty').hidden = showingFinance || !!note;
    get('breadcrumb').replaceChildren();
    if (note) {
      const crumbs: HTMLElement[] = [];
      for (let id = note.parentId; id; id = store.workspace.nodes[id].parentId) {
        const folder = id, crumb = el('button', 'breadcrumb-folder', store.workspace.nodes[id].name);
        crumb.type = 'button'; crumb.title = 'Show in sidebar'; crumb.onclick = () => showFolder(folder); crumbs.unshift(crumb);
      }
      for (const crumb of [el('span', '', 'Personal workspace'), ...crumbs]) get('breadcrumb').append(crumb, icon('chevron'));
      get('breadcrumb').append(el('span', 'breadcrumb-current', `${note.name}.md`));
      // A focused title keeps what is being typed, but never the name of the note shown before.
      if (document.activeElement !== title || shownNoteId !== note.id) title.value = note.name;
      document.title = `${note.name} — Noter`;
    } else document.title = 'Noter — a little room to think';
    if (shownNoteId !== (note?.id ?? null)) {
      find.close();
      if (shownNoteId) scrollPositions.set(shownNoteId, scroller.scrollTop);
      editor.load(note?.id ?? null, note?.markdown);
      get('backlinks').hidden = true;
      shownNoteId = note?.id ?? null;
      scroller.scrollTop = shownNoteId ? scrollPositions.get(shownNoteId) ?? 0 : 0;
      if (note) animateDocument(documentPage);
    }
    updateStats(); renderRecent(); outline.refresh();
    // Reading every note for links must not delay showing this one.
    scheduleBacklinks(30);
    if (showingFinance) document.title = 'Finance — Noter';
  }

  function renderCount() {
    const count = Object.values(store.workspace.nodes).filter(node => node.type === 'note').length;
    const visible = el('span', '', String(count)); visible.setAttribute('aria-hidden', 'true');
    get('note-count').replaceChildren(el('span', 'visually-hidden', `${count} ${count === 1 ? 'note' : 'notes'}`), visible);
  }

  let viewTimer: ReturnType<typeof setTimeout> | undefined;
  let keepEditorOnReload = false;
  // Tabs and folder state belong to this device; storing them in the synced workspace made every click a shared change.
  function persistView() {
    clearTimeout(viewTimer);
    viewTimer = setTimeout(() => {
      const { openTabs, activeNoteId, collapsedFolders } = store.workspace;
      void saveViewState({ openTabs, activeNoteId, collapsedFolders, sidebarWidth, sidebarHidden, outlineOpen }).catch(() => { /* Tabs still work if device preferences cannot be saved. */ });
    }, 300);
  }

  store.subscribe((change, id) => {
    if (change === 'structure' || change === 'reset') { resolver = null; files = null; }
    if (applyingDisk) {
      // Incoming changes to other notes must not reset the caret, selection or undo history of the open note.
      if (!keepEditorOnReload) { editor.reset(); scrollPositions.clear(); shownNoteId = null; }
      tree.reset(); applySettings(store.workspace.settings); tree.render(); tabs.render(); search.reset(); renderNote(); renderCount(); return;
    }
    if (change === 'tabs' || change === 'folders') {
      if (change === 'tabs') { tabs.render(); tree.activeState(); if (id) tree.reveal(); renderNote(); search.render(); } else tree.folderState();
      persistView(); return;
    }
    editVersion++; unsaved = true; changedSinceLoad = true;
    if (change === 'reset') {
      editor.reset(); tree.reset(); scrollPositions.clear(); shownNoteId = null;
      applySettings(store.workspace.settings); finance.refresh(); tree.render(); tabs.render(); search.reset(); renderNote(); renderCount(); saveNow(); return;
    }
    if (change === 'structure') { tree.render(); tabs.render(); search.render(); renderNote(); renderCount(); persistView(); editor.refreshLinks(); }
    if (change === 'relinked') { const position = scroller.scrollTop; editor.load(shownNoteId, store.activeNote?.markdown, true); scroller.scrollTop = position; }
    if (change === 'content') { clearTimeout(statsTimer); statsTimer = setTimeout(updateStats, 150); scheduleBacklinks(); if (get<HTMLInputElement>('search').value.trim()) search.render(); }
    if (change === 'settings') { applySettings(store.workspace.settings); finance.refresh(); }
    scheduleSave();
  });

  get('new-note').prepend(icon('plus'));
  get('new-folder').append(icon('folderPlus'));
  get('collapse-folders').append(icon('collapseAll'));
  get('expand-folders').append(icon('expandAll'));
  get('settings').prepend(icon('settings'));
  get('clear-search').append(icon('close'));
  get('shortcuts').append(icon('help'));
  get('shortcuts').onclick = openShortcuts;
  writingButton.append(icon('focus'));
  sidebarButton.append(icon('sidebar'));
  outlineButton.append(icon('outline'));
  outlineButton.title = `Outline (${mod} Shift O)`;
  outlineButton.setAttribute('aria-keyshortcuts', `${ariaMod}+Shift+O`);
  outlineButton.onclick = toggleOutline;
  sidebarButton.setAttribute('aria-keyshortcuts', `${ariaMod}+\\`);
  sidebarButton.onclick = () => toggleSidebar(!sidebarHidden);
  writingButton.title = `Enter writing view (${mod} .)`;
  writingButton.setAttribute('aria-label', 'Enter writing view'); writingButton.setAttribute('aria-pressed', 'false');
  writingButton.onclick = () => setWriting(!shell.classList.contains('is-writing'));
  get('quick-open').append(icon('search'));
  get('quick-open').title = `Quick open (${mod} P)`;
  get('quick-open').setAttribute('aria-label', 'Quick open');
  get('quick-open').setAttribute('aria-keyshortcuts', `${ariaMod}+P`);
  get('quick-open').onclick = quickOpen;
  get('note-actions').append(icon('more'));
  mount.querySelector('.search-field')!.prepend(icon('search'));
  mount.querySelector('.search-key')!.textContent = `${mod} Shift F`;
  get<HTMLInputElement>('search').setAttribute('aria-keyshortcuts', `${ariaMod}+Shift+F`);
  mount.querySelector('.new-note-key')!.textContent = `${mod} N`;
  get('new-note').onclick = () => createNote(tree.destination);
  get('new-note').setAttribute('aria-keyshortcuts', `${ariaMod}+N`);
  get('new-folder').onclick = () => void createFolder(tree.destination);
  get('collapse-folders').onclick = () => store.setAllFolders(true);
  get('expand-folders').onclick = () => store.setAllFolders(false);
  get('empty-create').onclick = () => createNote(null);
  get('settings').onclick = applicationSettings;
  noteMenuButton.onclick = () => {
    commitTitle();
    const note = store.activeNote; if (!note) return;
    const bounds = noteMenuButton.getBoundingClientRect(); nodeMenu(note, bounds.right - 210, bounds.bottom + 6, noteMenuButton, [{ label: 'Find in note', icon: 'search', hint: `${mod} F`, action: () => find.focus() }, { label: 'Replace in note', icon: 'edit', hint: `${mod} H`, action: () => find.focus(true) }]);
  };
  title.addEventListener('blur', () => { commitTitle(); if (store.activeNote) title.value = store.activeNote.name; });
  title.addEventListener('keydown', event => { if (event.key === 'Enter') { event.preventDefault(); commitTitle(); editor.focus(); } });

  // WebView2 (Windows) keeps browser keys and menus that would reload or print the whole app,
  // dropping undo history and edits still waiting for autosave; dropped files would replace the app.
  document.addEventListener('keydown', event => {
    const mod = (event.ctrlKey || event.metaKey) && !event.altKey;
    if (['F1', 'F3', 'F5'].includes(event.key) || (mod && ['r', 'p', 'f', 'g', 'h'].includes(event.key.toLowerCase()))) event.preventDefault();
    // Tabs switch before the editor sees the key, because Tab also indents lists and code there.
    if (event.key !== 'Tab' || !event.ctrlKey || event.altKey || event.metaKey || document.querySelector('dialog[open]')) return;
    event.preventDefault(); event.stopPropagation(); tabs.cycle(event.shiftKey ? -1 : 1);
  }, true);
  // The browser's own context menu never appears; text fields get Noter's cut/copy/paste menu instead.
  document.addEventListener('contextmenu', event => {
    if (event.defaultPrevented) return;
    event.preventDefault();
    const field = (event.target as Element).closest('input, textarea');
    if (!(field instanceof HTMLInputElement || field instanceof HTMLTextAreaElement) || field.disabled) return;
    if (field instanceof HTMLInputElement && !['text', 'search', 'url', 'email', 'tel', 'password', 'number'].includes(field.type)) return;
    field.focus();
    const selected = field instanceof HTMLInputElement && field.type === 'number' ? !!field.value : (field.selectionStart ?? 0) !== (field.selectionEnd ?? 0);
    const editable = !field.readOnly;
    const secret = field instanceof HTMLInputElement && field.type === 'password';
    showMenu(event.clientX, event.clientY, [
      { label: 'Cut', icon: 'cut', hint: `${mod} X`, disabled: !selected || !editable || secret, action: () => { field.focus(); document.execCommand('cut'); } },
      { label: 'Copy', icon: 'copy', hint: `${mod} C`, disabled: !selected || secret, action: () => { field.focus(); document.execCommand('copy'); } },
      { label: 'Paste', icon: 'paste', hint: `${mod} V`, disabled: !editable, action: () => void readClipboardText().then(text => { field.focus(); if (text) document.execCommand('insertText', false, text); }) },
      { label: 'Select all', icon: 'selectAll', hint: `${mod} A`, separator: true, action: () => { field.focus(); field.select(); } },
    ], field, 'Text actions');
  });
  for (const type of ['dragover', 'drop'] as const) document.addEventListener(type, event => {
    if (event.dataTransfer?.types.includes('Files')) { event.preventDefault(); event.dataTransfer.dropEffect = 'none'; }
  });
  // Chromium steps a focused number field when the wheel turns over it; scrolling must not change saved values.
  document.addEventListener('wheel', event => {
    if (event.target instanceof HTMLInputElement && event.target.type === 'number' && event.target === document.activeElement) event.target.blur();
  }, { passive: true });

  document.addEventListener('keydown', event => {
    if (document.querySelector('dialog[open]')) return;
    if (event.key === 'F1') { openShortcuts(); return; }
    if (event.key === 'F3') { if (!showingFinance && store.activeNote) find.step(event.shiftKey ? -1 : 1); return; }
    if (!(event.ctrlKey || event.metaKey) || event.altKey) return;
    if (!event.shiftKey && /^Digit[1-9]$/.test(event.code)) { event.preventDefault(); const digit = Number(event.code.slice(5)); tabs.go(digit === 9 ? -1 : digit - 1); return; }
    if (event.shiftKey && (event.key === 'PageUp' || event.key === 'PageDown')) { event.preventDefault(); tabs.shift(event.key === 'PageUp' ? -1 : 1); return; }
    switch (event.key.toLowerCase()) {
      case 's': event.preventDefault(); commitTitle(); void saveNow().then(success => { if (success) notify('Saved to workspace folder'); }); break;
      case 'f':
        if (event.shiftKey) { if (showingFinance) section(false); searchNotes(); }
        else if (showingFinance) finance.focusSearch();
        else if (store.activeNote) find.focus();
        else searchNotes();
        break;
      case 'e': if (showingFinance) { event.preventDefault(); finance.newEntry('expense'); } break;
      case 'i': if (showingFinance) { event.preventDefault(); finance.newEntry('income'); } break;
      case 't': if (event.shiftKey) { event.preventDefault(); tabs.reopen(); } else if (showingFinance) { event.preventDefault(); finance.newEntry('transfer'); } break;
      case 'h': if (!showingFinance && store.activeNote) find.focus(true); break;
      case 'p': event.preventDefault(); quickOpen(); break;
      case '.': if (!writingButton.hidden) { event.preventDefault(); setWriting(!shell.classList.contains('is-writing')); } break;
      case '\\': event.preventDefault(); if (showingFinance) break; if (shell.classList.contains('is-writing')) { setWriting(false); toggleSidebar(false); } else toggleSidebar(!sidebarHidden); break;
      case 'o': if (event.shiftKey) { event.preventDefault(); if (!panel.hidden && !shell.classList.contains('is-writing')) toggleOutline(); } break;
      case 'n': event.preventDefault(); createNote(tree.destination); break;
      case 'w': if (store.activeNote) { event.preventDefault(); commitTitle(); void tabs.close(store.activeNote.id); } break;
    }
  });
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') { commitTitle(); void saveNow(); }
    else void checkSyncedFiles(true);
  });

  async function exportNotes() {
    commitTitle();
    await writeDocument('noter-notes-backup.json', new TextEncoder().encode(JSON.stringify(store.workspace, null, 2)));
  }
  async function importNotes() {
    const file = await readDocument('json'); if (!file) return;
    const next = validateWorkspace(JSON.parse(new TextDecoder().decode(file.bytes)));
    const answer = await askDialog({ title: 'Restore notes backup?', description: 'Replace notes, folders, and settings with this backup. Finance is kept. Export your current notes first if you need them.', submit: 'Restore notes', danger: true });
    if (answer) { store.replace(next); await saveNow(); }
  }
  async function switchFolder() {
    commitTitle(); if (!await saveNow() || finance.isBusy()) { notify('Finish saving your changes before switching folders.'); return; }
    try { await flushFiles(); if (await chooseFolder()) location.reload(); } catch (error) { notify(problemText(error)); }
  }
  async function reloadFiles(automatic = false) {
    if (polling || finance.isBusy()) return;
    commitTitle(); clearTimeout(saveTimer);
    polling = true;
    try {
      if (unsaved) {
        const answer = await askDialog({ title: 'Keep both versions', description: 'Keep your changed notes as Markdown copies in a Recovered edits folder, and back up your full workspace before loading synced files. Cancel to keep editing.', submit: 'Keep edits and reload' });
        if (!answer) { scheduleSave(); return; }
      }
      await flushFiles().catch(() => {});
      const version = editVersion;
      const recovery = unsaved ? await preserveWorkspaceEdits(structuredClone(store.workspace)) : null;
      if (recovery) { warning.textContent = `Your edits were backed up to ${recovery.snapshot}${recovery.folder ? ` and copied into ${recovery.folder}` : ''}.`; warning.hidden = false; }
      const snapshot = await readWorkspaceSnapshot();
      if (version !== editVersion) { notify('Finish editing before reloading synced files.'); return; }
      const current = store.workspace, active = store.activeNote;
      const next = applyView(validateWorkspace(snapshot.workspace), { openTabs: current.openTabs, activeNoteId: current.activeNoteId, collapsedFolders: current.collapsedFolders });
      const incoming = active ? next.nodes[active.id] : null;
      keepEditorOnReload = !recovery && next.activeNoteId === active?.id && incoming?.type === 'note' && incoming.markdown === active.markdown;
      adoptWorkspaceSnapshot(snapshot); applyingDisk = true; store.replace(next); applyingDisk = false; keepEditorOnReload = false; unsaved = false; loaded.warning = undefined;
      await finance.reload(); warning.hidden = recovery === null; saveStatus.dataset.state = 'saved'; get('save-label').textContent = recovery ? 'Both versions kept' : 'Synced files loaded'; if (recovery || !automatic) notify(recovery ? 'Your edits were preserved; synced files loaded' : 'Workspace reloaded from files');
    } catch (error) {
      const notice = await missingFilesNotice(() => void reloadFiles());
      const shown = warning.hidden ? null : warning.querySelector<HTMLElement>('.missing-files');
      // Checks repeat every few seconds; the same list keeps its button and focus.
      if (!notice) warning.textContent = problemText(error); else if (shown?.dataset.missing !== notice.dataset.missing) warning.replaceChildren(notice);
      warning.hidden = false;
    }
    finally { applyingDisk = false; keepEditorOnReload = false; polling = false; }
  }
  document.documentElement.dataset.desktop = 'true';
  const currentWindow = getCurrentWindow();
  let closing = false;
  await currentWindow.onCloseRequested(async event => {
    event.preventDefault();
    if (closing) return;
    closing = true;
    try {
      commitTitle();
      if (finance.isBusy()) { notify('Wait for Finance to finish saving before closing.'); return; }
      const saved = await saveNow() || !unsaved;
      const problem = saved ? await flushFiles().then(() => '', String) : warning.querySelector('span')?.textContent || 'Your notes could not be saved.';
      if (problem && !await askDialog({ title: 'Close without saving?', description: `Your latest changes are not saved and will be lost. ${problem}`, submit: 'Close without saving', danger: true })) return;
      await currentWindow.destroy();
    } catch (error) { notify(problemText(error)); }
    finally { closing = false; }
  });
  await listen<string>('desktop-command', event => {
    if (event.payload === 'quit') { void currentWindow.close(); return; }
    if (document.querySelector('dialog[open]')) return;
    if (event.payload === 'new-note') void createNote(tree.destination);
    if (event.payload === 'settings') applicationSettings();
    if (event.payload === 'save') { commitTitle(); void saveNow(); }
    if (event.payload === 'folder') void switchFolder();
    if (event.payload === 'reload') void reloadFiles();
  });
  async function checkSyncedFiles(force = false) {
    if (document.hidden || checkingFiles || polling || unsaved || finance.isBusy() || document.querySelector('dialog[open]')) return;
    // Loading synced files would rename the note to the part of the title typed so far.
    if (document.activeElement === title && title.value.trim() !== store.activeNote?.name) return;
    checkingFiles = true;
    try {
      const results = await Promise.allSettled([workspaceChanged(force), financeChanged()]);
      if (document.hidden || unsaved || finance.isBusy() || document.querySelector('dialog[open]')) return;
      if (results.some(result => result.status === 'fulfilled' && result.value)) { await reloadFiles(true); return; }
      const failed = results.find(result => result.status === 'rejected');
      if (failed?.status === 'rejected') { warning.textContent = `Could not check synced files: ${String(failed.reason)}`; warning.hidden = false; }
    } finally { checkingFiles = false; }
  }
  setInterval(() => void checkSyncedFiles(), 5000);

  const view = await readViewState();
  setSidebar(typeof view?.sidebarWidth === 'number' ? view.sidebarWidth : 300, view?.sidebarHidden === true);
  setOutline(view?.outlineOpen === true);
  applySettings(store.workspace.settings); tree.render(); tabs.render(); renderNote(); renderCount();
  try { const startup = store.workspace.settings.startupSection; if ((startup === 'last' ? await readLastSection() : startup) === 'finance') section(true); } catch { if (store.workspace.settings.startupSection === 'finance') section(true); }
  if (loaded.warning) { warning.textContent = loaded.warning; warning.hidden = false; }
  void pruneBackups().catch(() => { /* Old copies are removed the next time the workspace opens. */ });
}
