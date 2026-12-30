import { workspacePath, readTheme, saveTheme, type Theme } from '../desktop/platform';
import type { Store } from '../state/workspace';
import { demoWorkspace, emptyWorkspace } from '../state/demo';
import { el, button, problemText } from '../ui/dom';
import { icon } from '../ui/icons';
import { askDialog } from '../ui/dialog';
import { animateOut } from '../ui/motion';
import type { Settings } from '../types';
import { defaultSettings } from './model';

export function applySettings(settings: Settings) {
  const root = document.documentElement;
  root.style.setProperty('--editor-font-size', `${settings.fontSize}px`);
  root.style.setProperty('--document-width', `${settings.documentWidth}px`);
  root.dataset.editorFont = settings.fontStyle;
  root.dataset.density = settings.density;
  root.dataset.motion = settings.motion;
  root.dataset.accent = settings.accentColor;
  root.dataset.noteStats = String(settings.showNoteStats);
  root.dataset.financeDensity = settings.financeTableDensity;
  const editor = document.querySelector<HTMLElement>('#editor'); if (editor) editor.spellcheck = settings.spellcheck;
}

export function openSettings(store: Store, accounts: string[] = [], dataActions?: { reload: () => Promise<void>; chooseFolder: () => Promise<void>; showDeleted: () => Promise<void>; exportNotes: () => Promise<void>; importNotes: () => Promise<void> }) {
  if (document.querySelector('.settings-dialog')) return;
  const dialog = el('dialog', 'dialog settings-dialog');
  dialog.setAttribute('aria-labelledby', 'settings-title');
  const side = el('div', 'settings-side'), content = el('div', 'settings-content');
  const title = el('h2', '', 'Settings'); title.id = 'settings-title';
  const close = button('Close settings', 'icon-button settings-close'); close.append(icon('close'));
  const navigation = el('div', 'settings-navigation'); navigation.setAttribute('role', 'tablist'); navigation.setAttribute('aria-label', 'Settings sections');
  const horizontalNavigation = matchMedia('(max-width: 640px)');
  const updateNavigationOrientation = () => navigation.setAttribute('aria-orientation', horizontalNavigation.matches ? 'horizontal' : 'vertical');
  updateNavigationOrientation(); horizontalNavigation.addEventListener('change', updateNavigationOrientation);
  const panels = ([['Appearance', 'palette'], ['Workspace', 'folder'], ['Finance', 'table']] as const).map(([name, symbol], index) => {
    const tab = button(name, 'settings-tab'); tab.append(icon(symbol), name); tab.setAttribute('role', 'tab'); tab.id = `settings-tab-${index}`;
    const panel = el('section', 'settings-panel'); panel.id = `settings-panel-${index}`; panel.setAttribute('role', 'tabpanel'); panel.setAttribute('aria-labelledby', tab.id);
    tab.setAttribute('aria-controls', panel.id); navigation.append(tab); return { tab, panel };
  });
  function show(index: number, focus = false) {
    panels.forEach((item, current) => { item.tab.setAttribute('aria-selected', String(index === current)); item.tab.tabIndex = index === current ? 0 : -1; item.panel.hidden = index !== current; }); content.scrollTop = 0;
    if (focus) panels[index].tab.focus();
  }
  panels.forEach((item, index) => {
    item.tab.onclick = () => show(index);
    item.tab.onkeydown = event => {
      if (event.altKey || event.ctrlKey || event.metaKey) return;
      const forward = horizontalNavigation.matches ? event.key === 'ArrowRight' : event.key === 'ArrowDown';
      const backward = horizontalNavigation.matches ? event.key === 'ArrowLeft' : event.key === 'ArrowUp';
      const next = forward ? (index + 1) % panels.length : backward ? (index + panels.length - 1) % panels.length : event.key === 'Home' ? 0 : event.key === 'End' ? panels.length - 1 : -1;
      if (next >= 0) { event.preventDefault(); show(next, true); }
    };
  });
  side.append(title, navigation); content.append(...panels.map(item => item.panel)); dialog.append(side, content, close); show(0);
  let section = panels[0].panel;

  const group = (name: string) => section.append(el('h3', 'settings-group', name));

  function row(label: string, description: string, control: HTMLElement) {
    const wrapper = el('div', 'setting-row');
    const copy = el('div', 'setting-copy');
    const name = el('label', 'setting-label', label);
    const id = `setting-${label.toLowerCase().replace(/\s+/g, '-')}`;
    const help = el('p', 'setting-description', description);
    help.id = `${id}-description`;
    const describe = (target: HTMLElement) => target.setAttribute('aria-describedby', [target.getAttribute('aria-describedby'), help.id].filter(Boolean).join(' '));
    const field = control.matches('input,select') ? control : control.querySelector<HTMLElement>('input,select');
    if (field) { field.id = id; name.htmlFor = id; describe(field); }
    else if (control.matches('button')) { control.setAttribute('aria-label', `${label}: ${control.textContent}`); describe(control); }
    else { name.id = `${id}-label`; control.setAttribute('aria-labelledby', name.id); describe(control); }
    copy.append(name, help); wrapper.append(copy, control); section.append(wrapper);
  }

  function segmentSetting<K extends keyof Settings>(key: K, label: string, description: string, options: [Settings[K], string][]) {
    const control = el('div', 'segment-options'); control.setAttribute('role', 'group');
    for (const [value, text] of options) {
      const option = button(text, 'segment-option'); option.textContent = text; option.dataset.setting = `${key}-${value}`;
      option.setAttribute('aria-pressed', String(store.workspace.settings[key] === value));
      option.onclick = () => {
        store.configure({ [key]: value });
        control.querySelectorAll('button').forEach(item => item.setAttribute('aria-pressed', String(item === option)));
      };
      control.append(option);
    }
    row(label, description, control);
  }
  const preview = el('div', 'font-preview');
  const firstLine = store.activeNote?.markdown.split('\n').find(line => line.trim());
  const previewLine = firstLine?.startsWith('```') ? undefined : firstLine?.replace(/^[#>]+\s*/, '').replace(/[`*_]/g, '');
  preview.append(el('p', 'font-preview-title', store.activeNote?.name ?? 'A little room to think'), el('p', 'font-preview-body', previewLine ?? 'Make the page feel like your own.'));
  group('Page'); section.append(preview);
  segmentSetting('fontStyle', 'Document font', 'Choose the character of your page.', [['sans', 'Sans'], ['serif', 'Serif'], ['mono', 'Mono']]);

  const font = el('div', 'font-control');
  const range = el('input'); range.type = 'range'; range.min = '14'; range.max = '24'; range.step = '1';
  range.value = String(store.workspace.settings.fontSize); range.setAttribute('aria-label', 'Editor font size'); range.setAttribute('aria-valuetext', `${range.value} pixels`);
  const output = el('output', '', `${range.value}px`);
  font.append(range, output);
  range.oninput = () => { output.value = `${range.value}px`; range.setAttribute('aria-valuetext', `${range.value} pixels`); document.documentElement.style.setProperty('--editor-font-size', `${range.value}px`); };
  range.onchange = () => store.configure({ fontSize: Number(range.value) });
  row('Editor type size', 'A comfortable size for your words.', font);
  output.htmlFor = range.id;

  function selectSetting<K extends keyof Settings>(key: K, label: string, description: string, options: [string, string][]) {
    const select = el('select', 'setting-select');
    options.forEach(([value, text]) => { const option = el('option', '', text); option.value = value; select.append(option); });
    select.value = String(store.workspace.settings[key]);
    select.onchange = () => store.configure({ [key]: ['autosaveDelay', 'financePageSize'].includes(key) ? Number(select.value) : select.value });
    row(label, description, select);
  }
  segmentSetting('documentWidth', 'Reading width', 'A little more space, or a closer focus.', [[720, 'Narrow'], [790, 'Balanced'], [850, 'Wide']]);
  group('Interface');
  const themes = el('div', 'segment-options'); themes.setAttribute('role', 'group');
  let themeChanged = false, themeSave = Promise.resolve();
  const pressTheme = (theme: Theme) => themes.querySelectorAll('button').forEach(item => item.setAttribute('aria-pressed', String(item.dataset.theme === theme)));
  for (const [value, text] of [['dark', 'Dark'], ['light', 'Light'], ['system', 'System']] as const) {
    const option = button(text, 'segment-option'); option.textContent = text; option.dataset.theme = value; option.setAttribute('aria-pressed', 'false');
    option.onclick = () => { themeChanged = true; pressTheme(value); themeSave = themeSave.then(() => saveTheme(value)).catch(() => { /* The window has already switched; only the next start would use the old theme. */ }); };
    themes.append(option);
  }
  void readTheme().then(theme => { if (!themeChanged) pressTheme(theme); }).catch(() => { if (!themeChanged) pressTheme('dark'); });
  row('Theme', 'Bright or dark, on this computer only.', themes);
  segmentSetting('density', 'Sidebar spacing', 'Give the sidebar a little more room.', [['comfortable', 'Comfortable'], ['compact', 'Compact']]);
  segmentSetting('accentColor', 'Accent color', 'Highlights, buttons, and selection.', [['blue', 'Soft blue'], ['green', 'Sage green'], ['purple', 'Lavender']]);
  segmentSetting('motion', 'Animation', 'Set the pace of the interface.', [['full', 'Natural'], ['subtle', 'Subtle'], ['none', 'None']]);
  function toggleSetting(key: 'spellcheck' | 'showNoteStats' | 'financeRememberEntries' | 'financeShowAccountNotes', label: string, description: string) {
    const control = el('input', 'setting-checkbox'); control.type = 'checkbox'; control.setAttribute('role', 'switch'); control.checked = store.workspace.settings[key]; control.onchange = () => store.configure({ [key]: control.checked }); row(label, description, control);
  }
  section = panels[1].panel;
  group('General');
  selectSetting('startupSection', 'Start in', 'The section shown when you next open Noter.', [['last', 'Last used section'], ['notes', 'Notes'], ['finance', 'Finance']]);
  toggleSetting('spellcheck', 'Spellcheck', 'Check spelling while writing notes.');
  toggleSetting('showNoteStats', 'Word and character counts', 'Show note statistics in the status bar.');
  selectSetting('autosaveDelay', 'Autosave', 'How soon edits are stored on this device.', [['250', '250 ms'], ['650', '650 ms'], ['1200', '1.2 seconds'], ['2000', '2 seconds']]);
  const restore = button('Restore demo notes', 'button-secondary'); restore.textContent = 'Restore demo';
  restore.onclick = async () => {
    const confirmed = await askDialog({ title: 'Restore the demo workspace?', description: 'This replaces your current notes and folders with the original examples. Your appearance settings will stay.', submit: 'Restore demo', danger: true });
    if (confirmed) { const next = demoWorkspace(); next.settings = { ...store.workspace.settings }; store.replace(next); }
  };
  const erase = button('Erase notes', 'button-danger'); erase.textContent = 'Erase…';
  erase.onclick = async () => {
    const confirmed = await askDialog({ title: 'Erase notes and reset settings?', description: 'This removes notes, folders, and open tabs, and resets preferences. Deleted notes stay in Recently deleted for 30 days. Your Finance transactions and accounts are kept.', submit: 'Erase notes', danger: true });
    if (confirmed) { store.replace(emptyWorkspace()); void finish(); }
  };
  if (dataActions) {
    const result = el('p', 'setting-description settings-result'); result.setAttribute('role', 'status');
    const dataControls: HTMLButtonElement[] = []; let dataBusy = false;
    const dataButton = (label: string, callback: () => Promise<void>) => {
      const control = button(label, 'button-secondary'); control.textContent = label;
      control.onclick = async () => {
        if (dataBusy) return;
        dataBusy = true; dataControls.forEach(item => { item.disabled = true; });
        try { await callback(); result.textContent = ''; result.setAttribute('role', 'status'); }
        catch (error) { result.textContent = problemText(error); result.setAttribute('role', 'alert'); }
        finally { dataBusy = false; dataControls.forEach(item => { item.disabled = false; }); }
      };
      dataControls.push(control);
      return control;
    };
    group('Files');
    row('Workspace folder', workspacePath || 'Notes are Markdown files in your workspace folder.', dataButton('Change folder', dataActions.chooseFolder));
    row('Synced files', 'Load changes from your other devices now.', dataButton('Reload', async () => { dialog.close(); await dataActions.reload(); }));
    row('Recently deleted', 'Restore notes deleted in the last 30 days.', dataButton('Open', async () => { await dataActions.showDeleted(); dialog.close(); }));
    const backup = el('div', 'settings-buttons'); backup.setAttribute('role', 'group'); backup.append(dataButton('Export', dataActions.exportNotes), dataButton('Restore', dataActions.importNotes));
    row('Notes backup', 'One file with all notes, folders and settings. Finance is separate.', backup);
    section.append(result);
  }
  group('Start over');
  row('Demo notes', 'Replace your notes with the original examples.', restore);
  row('Erase notes', 'Remove all notes and reset settings. Finance is kept.', erase);
  section = panels[2].panel;
  group('Amounts and dates');
  selectSetting('financeCurrency', 'Currency display', 'Labels amounts only; no conversion is performed. Use one currency for all accounts.', [['', 'No currency label'], ['AZN', 'AZN — Manat'], ['USD', 'USD — Dollar'], ['EUR', 'EUR — Euro'], ['GBP', 'GBP — Pound'], ['TRY', 'TRY — Lira']]);
  selectSetting('financeDateFormat', 'Date display', 'How transaction dates appear in the table.', [['iso', 'YYYY-MM-DD'], ['dmy', 'DD/MM/YYYY'], ['mdy', 'MM/DD/YYYY']]);
  group('Transaction list');
  segmentSetting('financeTableDensity', 'Transaction spacing', 'Choose how much space each row uses.', [['compact', 'Compact'], ['comfortable', 'Comfortable']]);
  selectSetting('financePageSize', 'Transactions per page', 'How many matching entries appear at once.', [['25', '25'], ['50', '50'], ['100', '100'], ['200', '200']]);
  group('New entries');
  const accountOptions: [string, string][] = [['', 'Automatic'], ...accounts.map(name => [name, name] as [string, string])];
  const defaultAccount = store.workspace.settings.financeDefaultAccount;
  if (defaultAccount && !accounts.includes(defaultAccount)) accountOptions.push([defaultAccount, `${defaultAccount} (unavailable)`]);
  selectSetting('financeDefaultAccount', 'Default account', 'Use this account for new entries. Automatic uses the last account when remembering entries is on.', accountOptions);
  toggleSetting('financeRememberEntries', 'Remember entry choices', 'Reuse your last account and category for the next entry.');
  toggleSetting('financeShowAccountNotes', 'Account notes', 'Show account notes underneath each balance.');
  section.append(el('p', 'setting-description settings-result', 'Finance data is stored in .noter inside your synced folder. Use Export Excel backup for a workbook copy.'));
  const reset = button('Reset preferences', 'button-secondary'); reset.textContent = 'Reset preferences';
  reset.onclick = async () => {
    const answer = await askDialog({ title: 'Reset preferences?', description: 'Restore default appearance, workspace, and Finance preferences. Your notes, transactions, and accounts are kept.', submit: 'Reset preferences' });
    if (answer) { store.configure({ ...defaultSettings }); dialog.close(); }
  };
  side.append(reset);
  let closing = false;
  async function finish() {
    if (closing) return;
    closing = true; await animateOut(dialog); dialog.close();
  }
  close.onclick = () => void finish();
  dialog.addEventListener('cancel', event => { event.preventDefault(); void finish(); });
  dialog.addEventListener('click', event => {
    const bounds = dialog.getBoundingClientRect();
    if (event.target === dialog && (event.clientX < bounds.left || event.clientX > bounds.right || event.clientY < bounds.top || event.clientY > bounds.bottom)) void finish();
  });
  dialog.addEventListener('close', () => { horizontalNavigation.removeEventListener('change', updateNavigationOrientation); dialog.remove(); }, { once: true });
  document.body.append(dialog); dialog.showModal(); panels[0].tab.focus();
}
