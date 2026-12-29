import { button, el, modifierKey as mod } from './dom';
import { icon } from './icons';

const groups: [string, [string, string][]][] = [
  ['Find', [['Find in this note', `${mod} F`], ['Replace in this note', `${mod} H`], ['Next or previous match', 'F3 / Shift F3'], ['Search all notes', `${mod} Shift F`], ['Quick open', `${mod} P`]]],
  ['Tabs', [['Next or previous tab', 'Ctrl Tab / Ctrl Shift Tab'], ['Go to tab 1–8, or the last', `${mod} 1–8 / ${mod} 9`], ['Move tab left or right', `${mod} Shift PgUp / PgDn`], ['Close tab', `${mod} W or middle click`], ['Reopen closed tab', `${mod} Shift T`]]],
  ['Notes', [['New note', `${mod} N`], ['Save now', `${mod} S`], ['Show or hide sidebar', `${mod} \\`], ['Outline', `${mod} Shift O`], ['Writing view', `${mod} .`]]],
  ['Writing', [['Bold, italic, link', `${mod} B / I / K`], ['Insert a block', '/'], ['Turn block into…', `${mod} /`], ['Duplicate block', `${mod} D`], ['Move block up or down', `${mod} Shift ↑ / ↓`], ['Select block', 'Esc'], ['Undo or redo', `${mod} Z / ${mod} Y`]]],
  ['Finance', [['New expense, income, transfer', `${mod} E / I / T`], ['Search transactions', `${mod} F`]]],
];

export function openShortcuts() {
  const dialog = el('dialog', 'dialog shortcuts-dialog'); dialog.setAttribute('aria-labelledby', 'shortcuts-title');
  const header = el('div', 'dialog-header'), title = el('h2', '', 'Keyboard shortcuts'); title.id = 'shortcuts-title';
  const close = button('Close keyboard shortcuts'); close.append(icon('close')); close.onclick = () => dialog.close(); header.append(title, close);
  const columns = el('div', 'shortcuts-columns');
  for (const [name, entries] of groups) {
    const section = el('section'), list = el('dl');
    for (const [label, keys] of entries) { const row = el('div'), value = el('dd'); value.append(el('kbd', '', keys)); row.append(el('dt', '', label), value); list.append(row); }
    section.append(el('h3', '', name), list); columns.append(section);
  }
  dialog.append(header, columns);
  dialog.onclick = event => {
    const bounds = dialog.getBoundingClientRect();
    if (event.target === dialog && (event.clientX < bounds.left || event.clientX > bounds.right || event.clientY < bounds.top || event.clientY > bounds.bottom)) dialog.close();
  };
  dialog.addEventListener('close', () => dialog.remove(), { once: true });
  document.body.append(dialog); dialog.showModal(); close.focus();
}
