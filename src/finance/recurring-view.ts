import { el, button } from '../ui/dom';
import { icon } from '../ui/icons';
import { askDialog } from '../ui/dialog';
import type { Finance } from './model';
import { repeats, type Recurring } from './recurring';

export const recurringTitle = (rule: Recurring) => rule.payee || rule.note || [rule.category, rule.subcategory].filter(Boolean).join(' / ') || rule.kind[0].toUpperCase() + rule.kind.slice(1);
export const recurringAccounts = (rule: Recurring) => rule.to ? `${rule.account} → ${rule.to}` : rule.account;

export function showRecurring(getFinance: () => Finance, commit: (next: Finance) => Promise<boolean>, format: (cents: number) => string, formatDate: (date: string) => string, edit: (rule: Recurring, done: () => void) => void, restoreFocus: () => void) {
  const dialog = el('dialog', 'dialog finance-dialog finance-planned-dialog finance-recurring-dialog'); dialog.setAttribute('aria-label', 'Recurring entries');
  const header = el('div', 'dialog-header'), close = button('Close recurring entries'); close.append(icon('close')); close.onclick = () => dialog.close();
  header.append(el('h2', '', 'Recurring entries'), close);
  const list = el('div', 'finance-planned-list'); list.setAttribute('role', 'list'); list.setAttribute('aria-label', 'Recurring entries');
  const status = el('p', 'finance-error'); status.setAttribute('role', 'status');
  let busy = false;
  dialog.append(header, el('p', 'dialog-description', 'Noter reminds you when an entry is due, and you add it with one click. To create one, choose Repeats when you add an expense, income or transfer.'), list, status);
  function action(label: string, text: string, run: () => void) { const control = button(label, 'button-secondary'); control.textContent = text; control.disabled = busy; control.onclick = run; return control; }
  async function remove(rule: Recurring) {
    if (busy) return;
    const confirmed = await askDialog({ title: 'Stop this recurring entry?', description: `“${recurringTitle(rule)}” will no longer come up. Entries already added are kept.`, submit: 'Stop repeating', danger: true });
    if (!confirmed || busy) return;
    busy = true; status.textContent = 'Saving…'; status.setAttribute('role', 'status'); render(); close.disabled = true;
    try {
      const finance = getFinance();
      if (await commit({ ...finance, recurring: (finance.recurring ?? []).filter(item => item.id !== rule.id) })) status.textContent = '';
      else { status.textContent = 'Could not save. Please try again.'; status.setAttribute('role', 'alert'); }
    } catch (error) { status.textContent = error instanceof Error ? error.message : 'Could not save. Please try again.'; status.setAttribute('role', 'alert'); }
    finally { busy = false; render(); close.disabled = false; close.focus(); }
  }
  function render() {
    list.replaceChildren();
    const rules = [...getFinance().recurring ?? []].sort((a, b) => a.next < b.next ? -1 : a.next > b.next ? 1 : 0);
    if (!rules.length) { const empty = el('p', 'finance-local', 'No recurring entries yet.'); empty.setAttribute('role', 'listitem'); empty.setAttribute('aria-live', 'polite'); list.append(empty); }
    for (const rule of rules) {
      const row = el('div', 'finance-planned-row'), info = el('div', 'finance-planned-name'), title = recurringTitle(rule);
      row.setAttribute('role', 'listitem');
      info.append(el('div', '', title), el('div', 'finance-local', `${repeats[rule.every]} · next ${formatDate(rule.next)} · ${recurringAccounts(rule)}`));
      row.append(info, el('strong', rule.kind === 'income' ? 'positive' : rule.kind === 'expense' ? 'negative' : '', format(rule.kind === 'expense' ? -rule.cents : rule.cents)),
        action(`Edit recurring entry ${title}`, 'Edit', () => edit(rule, () => { render(); close.focus(); })), action(`Stop recurring entry ${title}`, 'Stop', () => void remove(rule)));
      list.append(row);
    }
  }
  render(); document.body.append(dialog); dialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); }); dialog.addEventListener('close', () => { dialog.remove(); restoreFocus(); }, { once: true }); dialog.showModal();
}
