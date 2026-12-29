import type { DeletedNote } from '../desktop/platform';
import { button, el } from '../ui/dom';
import { icon } from '../ui/icons';
import { animateOut } from '../ui/motion';

/** Lists deleted notes; `restore` puts one back and returns its name and folder. */
export function openDeletedNotes(notes: DeletedNote[], restore: (note: DeletedNote) => string) {
  const dialog = el('dialog', 'dialog deleted-dialog');
  dialog.setAttribute('aria-labelledby', 'deleted-title');
  const header = el('div', 'dialog-header');
  const title = el('h2', '', 'Recently deleted'); title.id = 'deleted-title';
  const close = button('Close recently deleted'); close.append(icon('close')); header.append(title, close);
  const status = el('p', 'setting-description'); status.setAttribute('role', 'status');
  const list = el('div'); list.setAttribute('role', 'list'); list.setAttribute('aria-label', 'Deleted notes');
  const showEmpty = () => { if (!list.childElementCount) { const empty = el('p', 'setting-description', 'No deleted notes to restore.'); empty.setAttribute('role', 'listitem'); empty.setAttribute('aria-live', 'polite'); list.append(empty); } };
  for (const note of notes) {
    const folder = note.path.split('/').slice(0, -1).join(' / ');
    const place = !folder ? 'Top level' : note.parentId ? folder : `${folder} (folder deleted, restores to the top level)`;
    const row = el('div', 'setting-row');
    row.setAttribute('role', 'listitem');
    const copy = el('div', 'setting-copy');
    copy.append(el('div', 'setting-label', note.name), el('p', 'setting-description', `${place} · ${new Date(note.deletedAt).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })}`));
    const action = button(`Restore ${note.name}`, 'button-secondary'); action.textContent = 'Restore';
    action.onclick = () => {
      try {
        status.textContent = `Restored to ${restore(note)}.`; status.setAttribute('role', 'status');
        const next = (row.nextElementSibling ?? row.previousElementSibling)?.querySelector('button') ?? close;
        row.remove(); showEmpty(); next.focus();
      } catch (error) {
        status.textContent = error instanceof Error ? error.message : 'Could not restore this note.';
        status.setAttribute('role', 'alert');
      }
    };
    row.append(copy, action); list.append(row);
  }
  showEmpty();
  dialog.append(header, el('p', 'dialog-description', 'Notes are kept for 30 days after you delete them. Restoring never replaces an existing note.'), status, list);
  let closing = false;
  async function finish() {
    if (closing) return;
    closing = true; await animateOut(dialog); dialog.close();
  }
  close.onclick = () => void finish();
  dialog.addEventListener('cancel', event => { event.preventDefault(); void finish(); });
  dialog.addEventListener('close', () => dialog.remove(), { once: true });
  document.body.append(dialog); dialog.showModal(); close.focus();
}
