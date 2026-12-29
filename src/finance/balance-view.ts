import { el, button } from '../ui/dom';
import { icon } from '../ui/icons';
import { correctBalances, correctionCategory } from './balance-update';
import { balances, money, type Finance } from './model';

export function showBalanceUpdate(finance: Finance, today: string, commit: (next: Finance) => Promise<boolean>, format: (cents: number) => string, restoreFocus: () => void) {
  const dialog = el('dialog', 'dialog finance-dialog finance-planned-dialog'); dialog.setAttribute('aria-label', 'Update balances');
  const form = el('form'), header = el('div', 'dialog-header'), close = button('Close balance update'); close.append(icon('close')); close.onclick = () => dialog.close();
  header.append(el('h2', '', 'Update balances'), close);
  const list = el('div', 'finance-planned-list'), error = el('p', 'finance-error'); error.setAttribute('role', 'alert');
  const recorded = balances(finance), inputs = new Map<string, HTMLInputElement>();
  for (const account of finance.accounts.filter(item => !item.archived)) {
    const row = el('div', 'finance-planned-row'), info = el('label', 'finance-planned-name'), change = el('div', 'finance-local');
    const cents = recorded.get(account.name) ?? 0, input = el('input', 'field-input finance-real-balance');
    input.inputMode = 'decimal'; input.autocomplete = 'off'; input.placeholder = (cents / 100).toFixed(2); input.id = `finance-balance-${inputs.size}`; info.htmlFor = input.id;
    const show = () => {
      change.textContent = `Recorded ${format(cents)}`;
      if (input.value.trim()) try { const difference = money(input.value) - cents; change.textContent += ` · ${difference ? `change ${difference > 0 ? '+' : ''}${format(difference)}` : 'no change'}`; } catch { change.textContent += ' · check the amount'; }
    };
    input.oninput = show; show();
    info.append(el('div', '', account.name), change); row.append(info, input); list.append(row); inputs.set(account.name, input);
  }
  const actions = el('div', 'dialog-actions'), cancel = button('Cancel', 'button-secondary'), submit = el('button', 'button-primary', 'Update balances'); cancel.textContent = 'Cancel'; cancel.onclick = () => dialog.close(); submit.type = 'submit'; actions.append(cancel, submit);
  form.append(header, el('p', 'dialog-description', `Type what each account really holds today. Noter adds one entry in “${correctionCategory}” for every difference. Leave an account empty to keep it as it is.`), list, error, actions);
  let saving = false;
  form.onsubmit = async event => {
    event.preventDefault(); if (saving) return;
    try {
      const real = new Map<string, number>();
      for (const [account, input] of inputs) if (input.value.trim()) try { real.set(account, money(input.value)); } catch (problem) { input.focus(); throw new Error(`${account}: ${(problem as Error).message}`); }
      const next = correctBalances(finance, real, today);
      saving = submit.disabled = close.disabled = cancel.disabled = true;
      if (await commit(next)) { dialog.close(); return; }
      error.textContent = 'Could not save. Keep this dialog open and try again.';
    } catch (problem) { error.textContent = problem instanceof Error ? problem.message : 'Could not update balances.'; }
    saving = submit.disabled = close.disabled = cancel.disabled = false;
  };
  dialog.append(form); document.body.append(dialog); dialog.addEventListener('cancel', event => { if (saving) event.preventDefault(); });
  dialog.addEventListener('close', () => { dialog.remove(); restoreFocus(); }, { once: true }); dialog.showModal(); inputs.values().next().value?.focus();
}
