import { readDocument, writeDocument } from '../desktop/platform';
import { el, button, modifierKey } from '../ui/dom';
import { icon, type IconName } from '../ui/icons';
import { askDialog } from '../ui/dialog';
import { balances, money, saveTransaction, removeTransaction, type Finance, type Transaction } from './model';
import { importWorkbook, exportWorkbook } from './excel';
import { loadFinance, persistFinance } from './storage';
import { categoryCatalog, registerCategory } from './categories';
import { manageAccounts } from './account-manager';
import { updateAccount } from './accounts';
import { manageCategories } from './category-manager';
import { createCategorySelectors } from './category-selectors';
import { createBudgetView } from './budget-view';
import { showPlannedExpenses } from './planned-view';
import { showBalanceUpdate } from './balance-view';
import { addDue, dueEntries, nextDate, repeats, saveRecurring, skipDue, type Recurring, type Repeat } from './recurring';
import { recurringAccounts, recurringTitle, showRecurring } from './recurring-view';
import { createReportView } from './report-view';
import { monthRange } from './reports';
import { editTransactions } from './bulk-editor';
import { removeTransactions, restoreTransactions, transactionSelection } from './bulk';
import { balancesAfterTransactions, groupTransactionsByDate, projectTransactionBalances, summarizeTransactions } from './ledger';
import type { Settings } from '../types';
import { formatFinanceAmount, formatFinanceDate } from '../settings/model';

const today = () => { const now = new Date(); return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`; };
export function createFinance(root: HTMLElement, getSettings: () => Settings, openSettings: () => void, setDefaultAccount: (name: string) => void) {
  const format = (cents: number) => formatFinanceAmount(cents, getSettings().financeCurrency);
  let finance: Finance | undefined;
  let busy = false, loaded = false, loadError = false;
  let query = '', accountFilter = '', categoryFilter = '', from = '', until = '';
  let page = 0;
  let historyHead: HTMLElement;
  let grouping: 'date' | '' = 'date';
  const selected = new Set<string>();
  let balanceRows: Transaction[] | undefined;
  let runningBalances = new Map<string, number | null>();
  /** The last deletion, until the next Finance change. */
  let deleted: Transaction[] = [];
  const status = el('p', 'finance-status'); status.setAttribute('role', 'status');
  const body = el('div', 'finance-body'); root.append(body, status);
  const budgets = createBudgetView(() => finance!, commit, format);
  const reports = createReportView(() => finance!, format, (month, account) => {
    query = categoryFilter = ''; accountFilter = account; [from, until] = monthRange(month); page = 0; selected.clear(); render();
    root.querySelector('.finance-history')?.scrollIntoView({ block: 'start' }); root.querySelector<HTMLInputElement>('input[type="search"]')?.focus({ preventScroll: true });
  });
  let messageTimer: ReturnType<typeof setTimeout> | undefined;
  function message(text: string, error = false) {
    clearTimeout(messageTimer);
    status.textContent = text; status.classList.toggle('is-error', error); status.classList.toggle('has-undo', deleted.length > 0);
    if (!deleted.length) {
      // Good news leaves on its own; a problem stays until it is read.
      if (text && !error && !text.endsWith('…')) messageTimer = setTimeout(() => message(''), 4000);
      if (error && !loadError) status.append(action('Dismiss', () => message('')));
      return;
    }
    status.append(action('Undo delete', () => void undoRemoval()), action('Dismiss', () => { deleted = []; message(''); }));
    updateStatusActions();
  }
  function updateStatusActions() {
    status.querySelectorAll<HTMLButtonElement>('button').forEach(control => { control.disabled = busy; });
  }
  function action(label: string, callback: () => void, primary = false) {
    const control = button(label, primary ? 'button-primary' : 'button-secondary'); control.textContent = label; control.onclick = callback; control.disabled = busy; return control;
  }
  function iconAction(label: string, symbol: IconName, callback: () => void) {
    const control = action(label, callback); control.className = 'icon-button'; control.replaceChildren(icon(symbol)); return control;
  }
  async function commit(next: Finance): Promise<boolean> {
    if (busy) return false;
    busy = true; render(); message('Saving…');
    try {
      await persistFinance(next);
      if (categoryFilter && !categoryCatalog(next).some(item => item.name === categoryFilter)) {
        const previous = finance?.transactions.find(row => row.category === categoryFilter);
        categoryFilter = next.transactions.find(row => row.id === previous?.id)?.category ?? '';
      }
      if (accountFilter && !next.accounts.some(item => item.name === accountFilter)) {
        const previous = finance?.transactions.find(row => row.account === accountFilter);
        accountFilter = next.transactions.find(row => row.id === previous?.id)?.account ?? '';
      }
      finance = next; deleted = []; message('Saved on this device'); return true;
    }
    catch (error) { message(error instanceof Error ? error.message : String(error), true); return false; }
    finally { busy = false; render(); updateStatusActions(); }
  }
  const entries = (count: number) => `${count.toLocaleString()} ${count === 1 ? 'entry' : 'entries'}`;
  async function commitRemoval(next: Finance): Promise<boolean> {
    const kept = new Set(next.transactions.map(row => row.id)), removed = finance!.transactions.filter(row => !kept.has(row.id));
    if (!await commit(next)) return false;
    deleted = removed; message(`Deleted ${entries(removed.length)}`); return true;
  }
  async function undoRemoval() {
    if (!finance || busy) return;
    const count = finance.transactions.length;
    try {
      if (!await commit(restoreTransactions(finance, deleted))) return;
      message(`Restored ${entries(finance.transactions.length - count)}`);
      root.querySelector<HTMLInputElement>('input[type="search"]')?.focus({ preventScroll: true });
    } catch (error) { message(error instanceof Error ? error.message : String(error), true); }
  }
  async function chooseWorkbook() {
    if (busy || loadError) return;
    try {
      const file = await readDocument('xlsx'); if (!file) return;
      if (finance) {
        const confirmed = await askDialog({ title: 'Replace Finance data?', description: 'This replaces all transactions and accounts. Export a backup first if you want to keep your current data.', submit: 'Replace with workbook', danger: true });
        if (!confirmed) return;
      }
      busy = true; render(); message('Reading workbook…');
      const next = await importWorkbook(file.bytes, file.name);
      // Workbooks do not hold recurring entries; keep those that still fit the imported accounts.
      const names = new Set(next.accounts.map(account => account.name));
      const recurring = finance?.recurring?.filter(rule => names.has(rule.account) && (!rule.to || names.has(rule.to)));
      if (recurring) next.recurring = recurring;
      await persistFinance(next); finance = next; page = 0;
      selected.clear(); deleted = [];
      query = accountFilter = categoryFilter = from = until = '';
      message(`Imported ${next.transactions.length.toLocaleString()} transactions and ${next.accounts.length} accounts. Saved on this device.`);
    } catch (error) { message(error instanceof Error ? error.message : String(error), true); }
    finally { busy = false; render(); updateStatusActions(); }
  }
  async function download() {
    if (!finance || busy) return;
    if (!finance.template.length) { message('Excel export fills in an imported workbook. This Finance data was started without one; your entries are saved in the workspace folder.', true); return; }
    busy = true; render();
    try {
      if (await writeDocument(`bank-backup-${today()}.xlsx`, await exportWorkbook(finance))) message('Excel backup exported.');
    } catch (error) { message(error instanceof Error ? error.message : String(error), true); }
    finally { busy = false; render(); updateStatusActions(); }
  }
  function transactionDialog(kind: 'expense' | 'income' | 'transfer', existing?: Transaction, duplicate = false, rule?: Recurring, onClose?: () => void) {
    if (!finance || busy) return;
    const source = finance;
    const returnFocus = document.activeElement as HTMLElement | null;
    const returnRow = returnFocus?.closest<HTMLElement>('tr[data-transaction-id]')?.dataset.transactionId, returnLabel = returnFocus?.getAttribute('aria-label') ?? '';
    if (kind === 'transfer' && !existing && source.accounts.filter(item => !item.archived).length < 2) { message('Add or restore a second account to record a transfer.', true); return; }
    const linked = existing?.transferId ? source.transactions.find(row => row.transferId === existing.transferId && row.cents < 0) : undefined;
    const original = linked ?? existing;
    const destination = rule ? rule.to : original?.transferId ? source.transactions.find(row => row.transferId === original.transferId && row.cents > 0)?.account : '';
    if (original?.transferId) kind = 'transfer';
    const dialog = el('dialog', 'dialog finance-dialog');
    const form = el('form');
    const title = el('h2', '', `${original && !duplicate ? 'Edit' : 'New'} ${rule ? 'recurring ' : ''}${kind}`); title.id = 'finance-dialog-title'; dialog.setAttribute('aria-labelledby', title.id);
    const header = el('div', 'dialog-header'); const close = button('Close'); close.append(icon('close')); close.onclick = () => dialog.close(); header.append(title, close); form.append(header);
    const grid = el('div', 'finance-form-grid'); form.append(grid);
    function field(name: string, labelText: string, input: HTMLInputElement | HTMLSelectElement, required = true) {
      const label = el('label', 'field-label', labelText); input.name = name; input.className = 'field-input'; input.required = required; label.append(input); grid.append(label); return input;
    }
    function text(name: string, label: string, value: string, type = 'text', required = true) {
      const input = el('input'); input.type = type; input.value = value; input.maxLength = 2000; return field(name, label, input, required) as HTMLInputElement;
    }
    function select(name: string, label: string, values: string[], value: string) {
      const input = el('select'); for (const option of values) { const item = el('option', '', option); item.value = option; input.append(item); } input.value = values.includes(value) ? value : values[0]; return field(name, label, input) as HTMLSelectElement;
    }
    const date = text('date', rule ? 'Next date' : 'Date', duplicate ? today() : original?.date ?? today(), 'date');
    const amount = text('amount', 'Amount', original ? (Math.abs(original.cents) / 100).toFixed(2) : '', 'text'); amount.inputMode = 'decimal'; amount.placeholder = '0.00';
    const preferences = getSettings();
    const available = source.accounts.filter(item => !item.archived || item.name === original?.account || item.name === destination);
    const preferredAccount = available.some(account => !account.archived && account.name === preferences.financeDefaultAccount) ? preferences.financeDefaultAccount : '';
    const account = select('account', kind === 'transfer' ? 'From account' : 'Account', available.map(account => account.name), original?.account ?? (preferredAccount || (preferences.financeRememberEntries ? source.defaults?.account : '') || ''));
    let to: HTMLSelectElement | undefined;
    if (kind !== 'transfer') account.parentElement!.classList.add('is-wide');
    if (kind === 'transfer') to = select('destination', 'To account', available.map(account => account.name), destination || available.find(item => item.name !== account.value)?.name || '');
    function suggestions(input: HTMLInputElement, name: string, values: string[]) {
      const list = el('datalist'); list.id = `finance-${name}`; input.setAttribute('list', list.id);
      for (const value of [...new Set(values)].filter(Boolean)) { const option = el('option'); option.value = value; list.append(option); } form.append(list); return list;
    }
    const catalog = categoryCatalog(source);
    const selectors = createCategorySelectors(catalog, { category: kind === 'transfer' ? 'Transfer to other account' : original?.category ?? (preferences.financeRememberEntries ? source.defaults?.category : '') ?? '', subcategory: original?.subcategory ?? '' }, kind === 'transfer');
    grid.append(selectors.root);
    const payee = text('payee', 'Payee / payer', original?.payee ?? '', 'text', false);
    suggestions(payee, 'payees', source.transactions.map(row => row.payee));
    const note = text('note', 'Note', original?.note ?? '', 'text', false);
    const every = field('repeats', 'Repeats', el('select')) as HTMLSelectElement; every.required = false; every.parentElement!.classList.add('is-wide');
    for (const [value, label] of [...(rule ? [] : [['', 'Does not repeat']]), ...Object.entries(repeats)]) { const option = el('option', '', label); option.value = value; every.append(option); }
    every.value = rule?.every ?? '';
    // An entry added from a recurring one already repeats.
    every.parentElement!.hidden = !rule && !duplicate && !!original?.id.startsWith('recurring-');
    const schedule = el('p', 'finance-local'); schedule.setAttribute('role', 'status'); form.append(schedule);
    /** A new entry dated later waits until it is due instead of being added now. */
    const waits = () => !!every.value && !(original && !duplicate) && date.value > today();
    const following = () => nextDate({ start: date.value, every: every.value as Repeat }, date.value > today() ? date.value : today());
    const show = (value: string) => formatFinanceDate(value, preferences.financeDateFormat);
    const preview = el('div', 'finance-balance-preview'); preview.setAttribute('role', 'status'); preview.setAttribute('aria-live', 'polite'); preview.setAttribute('aria-atomic', 'true'); form.append(preview);
    const draftId = original && !duplicate ? original.id : crypto.randomUUID();
    function updatePreview() {
      schedule.textContent = rule || !every.value || !date.value ? '' : waits() ? `Nothing is added now. Noter reminds you on ${show(date.value)}.` : `Saved now. Noter reminds you again on ${show(following())}.`;
      preview.hidden = !!rule || waits(); if (preview.hidden) return;
      preview.replaceChildren(el('span', 'finance-account-label', 'Balance after saving'));
      try {
        const cents = money(amount.value); if (cents <= 0) throw new Error('Enter a positive amount to see the balance.');
        const values = projectTransactionBalances(source, { id: draftId, date: date.value, cents: kind === 'income' ? cents : -cents, account: account.value, category: '', subcategory: '', payee: '', note: '' }, to?.value);
        for (const name of new Set([account.value, ...(to ? [to.value] : [])])) {
          const value = values.get(name), item = el('div', 'finance-balance-preview-row');
          item.append(el('span', '', name), el('strong', value !== null && value !== undefined && value < 0 ? 'negative' : 'positive', value === null || value === undefined ? 'Out of range' : format(value))); preview.append(item);
        }
        preview.append(el('small', 'finance-local', 'Projected current balance, including all account transactions.'));
      } catch (error) { preview.append(el('span', 'finance-local', !amount.value.trim() ? 'Enter an amount to see the balance.' : error instanceof Error ? error.message : 'Check the transaction details.')); }
    }
    every.addEventListener('change', updatePreview); amount.addEventListener('input', updatePreview); date.addEventListener('input', updatePreview); account.addEventListener('change', updatePreview); to?.addEventListener('change', updatePreview); updatePreview();
    const error = el('p', 'finance-error'); error.setAttribute('role', 'alert'); form.append(error);
    if (kind === 'transfer' && !rule) form.append(el('p', 'dialog-description', 'Both account entries are saved together. Editing or deleting this transfer updates both entries.'));
    const actions = el('div', 'dialog-actions'), cancel = action('Cancel', () => dialog.close());
    const submit = el('button', 'button-primary', rule ? 'Save recurring entry' : 'Save transaction'); submit.type = 'submit'; actions.append(cancel, submit); form.append(actions);
    let saving = false;
    form.onsubmit = async event => {
      event.preventDefault(); if (saving) return;
      const controls = Array.from(form.querySelectorAll<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement | HTMLButtonElement>('input,select,textarea,button'));
      const disabledStates = controls.map(control => control.disabled);
      try {
        let cents: number;
        try { cents = money(amount.value); } catch (problem) { amount.focus(); throw problem; }
        if (cents <= 0) { amount.focus(); throw new Error('Enter a positive amount.'); }
        const selected = selectors.value();
        if (!selected.category && selected.subcategory) { selectors.root.querySelector<HTMLButtonElement>('button')?.focus(); throw new Error('Choose a category before adding a subcategory.'); }
        const row: Transaction = { id: original && !duplicate ? original.id : crypto.randomUUID(), date: date.value, cents: kind === 'income' ? cents : -cents, account: account.value, category: selected.category, subcategory: selected.subcategory, payee: payee.value.trim(), note: note.value.trim() };
        let next = rule || waits() ? { ...source } : saveTransaction(source, row, to?.value);
        if (every.value) {
          const { id: _, date: day, cents: signed, ...details } = row, repeat = every.value as Repeat;
          const start = rule && rule.next === day && rule.every === repeat ? rule.start : day;
          next = saveRecurring(next, { ...details, id: rule?.id ?? crypto.randomUUID(), kind, cents: Math.abs(signed), to: to?.value ?? '', every: repeat, start, next: rule || waits() ? day : following() });
        }
        next = registerCategory(next, row.category, row.subcategory);
        if (!rule) next.defaults = preferences.financeRememberEntries ? { account: row.account, category: kind === 'transfer' ? source.defaults?.category ?? '' : row.category } : undefined;
        saving = true; controls.forEach(control => { control.disabled = true; }); error.textContent = 'Saving…'; error.setAttribute('role', 'status');
        if (await commit(next)) dialog.close();
        else { error.textContent = 'Could not save. Keep this dialog open and try again.'; error.setAttribute('role', 'alert'); }
      } catch (problem) { error.textContent = problem instanceof Error ? problem.message : 'Could not save transaction.'; error.setAttribute('role', 'alert'); }
      finally { saving = false; controls.forEach((control, index) => { control.disabled = disabledStates[index]; }); }
    };
    dialog.append(form); document.body.append(dialog); dialog.addEventListener('cancel', event => { if (saving) event.preventDefault(); }); dialog.addEventListener('close', () => {
      dialog.remove(); onClose?.();
      // Saving redraws Finance, so the button that opened the dialog has to be found again.
      const redrawn = () => root.querySelector<HTMLElement>(`${returnRow ? `tr[data-transaction-id="${CSS.escape(returnRow)}"] ` : ''}button[aria-label="${CSS.escape(returnLabel)}"]`) ?? root.querySelector<HTMLElement>('[aria-label="Search transactions"]');
      if (!onClose) (returnFocus?.isConnected ? returnFocus : redrawn())?.focus();
    }, { once: true }); dialog.showModal(); amount.focus();
  }
  function editRecurring(rule: Recurring, done: () => void) {
    transactionDialog(rule.kind, { id: rule.id, date: rule.next, cents: rule.kind === 'income' ? rule.cents : -rule.cents, account: rule.account, category: rule.category, subcategory: rule.subcategory, payee: rule.payee, note: rule.note }, false, rule, done);
  }
  function dueSection() {
    const due = dueEntries(finance!, today());
    if (!due.length) return;
    const section = el('section', 'finance-budgets finance-due'); section.setAttribute('aria-label', 'Due entries');
    const heading = el('div', 'finance-budget-heading'), total = due.reduce((sum, item) => sum + item.dates.length, 0);
    const save = async (change: () => Finance, done: string) => {
      try { if (!await commit(change())) return; message(done); (root.querySelector<HTMLElement>('.finance-due button') ?? root.querySelector<HTMLElement>('.finance-entry button'))?.focus({ preventScroll: true }); }
      catch (error) { message(error instanceof Error ? error.message : String(error), true); }
    };
    heading.append(el('h2', '', 'Due now'));
    if (total > 1) heading.append(action(`Add all ${total}`, () => void save(() => addDue(finance!, due), `Added ${entries(total)}`)));
    section.append(heading);
    for (const { rule, dates } of due) {
      const row = el('div', 'finance-budget-row'), info = el('div', 'finance-budget-info'), title = recurringTitle(rule), day = formatFinanceDate(dates[0], getSettings().financeDateFormat);
      info.append(el('strong', '', title), el('span', 'finance-local', `${day}${dates.length > 1 ? ` · ${dates.length} due` : ''} · ${recurringAccounts(rule)}`));
      const add = action('Add', () => void save(() => addDue(finance!, [{ rule, dates: [dates[0]] }]), `Added ${title}`)), skip = action('Skip', () => void save(() => skipDue(finance!, { rule, dates }), `Skipped ${title} on ${day}`));
      add.setAttribute('aria-label', `Add ${title} on ${day}`); skip.setAttribute('aria-label', `Skip ${title} on ${day}`);
      const tools = el('div', 'finance-budget-actions'); tools.append(add, skip);
      row.append(info, el('strong', rule.kind === 'income' ? 'positive' : rule.kind === 'expense' ? 'negative' : '', format(rule.kind === 'expense' ? -rule.cents : rule.cents)), tools); section.append(row);
    }
    body.append(section);
  }
  async function remove(row: Transaction) {
    const confirmed = await askDialog({ title: row.transferId ? 'Delete this transfer?' : 'Delete this transaction?', description: row.transferId ? 'Both account entries will be deleted and balances recalculated.' : 'The account balance will be recalculated.', submit: 'Delete', danger: true });
    const rows = () => [...root.querySelectorAll<HTMLElement>('tr[data-transaction-id]')], index = rows().findIndex(item => item.dataset.transactionId === row.id);
    if (confirmed && finance && await commitRemoval(removeTransaction(finance, row.id))) (rows()[index] ?? rows().at(-1))?.querySelector<HTMLElement>('[aria-label="Delete"]')?.focus();
  }
  function render() {
    body.replaceChildren();
    const header = el('div', 'finance-header');
    const tools = el('div', 'finance-actions'); tools.append(action(finance ? 'Import workbook' : 'Import bank.xlsx', () => void chooseWorkbook()), action('Export Excel backup', () => void download())); tools.lastElementChild?.toggleAttribute('disabled', !finance || busy); tools.firstElementChild?.toggleAttribute('disabled', busy || loadError);
    tools.append(action('Settings', openSettings));
    header.append(el('h1', '', 'Finance'), tools); body.append(header);
    if (!loaded) { body.append(el('p', '', 'Opening Finance…')); return; }
    if (loadError) {
      const problem = el('div', 'finance-welcome');
      problem.append(el('h2', '', 'Finance could not be opened'), el('p', '', 'Noter could not read your Finance files, so nothing is shown or saved here. If Syncthing is still running, wait for it to finish, then try again.'), action('Try again', () => void open(), true));
      body.append(problem); return;
    }
    if (!finance) {
      const welcome = el('div', 'finance-welcome'); const symbol = el('span', 'finance-welcome-symbol'); symbol.append(icon('table')); welcome.append(symbol, el('h2', '', 'Bring your workbook into Noter'), el('p', '', 'Import bank.xlsx once. Your actions become transactions, account balances update automatically, and the other sheets stay in your Excel backups.'), action('Choose Excel workbook', () => void chooseWorkbook(), true), el('p', 'finance-local', 'Saved on this device. Export backups regularly.'));
      const start = el('form'), label = el('label', 'field-label', 'Or start without Excel: name your first account'), name = el('input', 'field-input');
      name.name = 'account'; name.required = true; name.maxLength = 120; name.placeholder = 'Cash'; name.autocomplete = 'off'; name.disabled = busy; label.append(name);
      const submit = el('button', 'button-secondary', 'Start with this account'); submit.type = 'submit'; submit.disabled = busy;
      start.append(label, submit);
      start.onsubmit = event => {
        event.preventDefault();
        try { void commit(updateAccount({ version: 1, accounts: [], transactions: [], categories: [], sourceName: 'Noter desktop', template: new Uint8Array() }, undefined, name.value, '')); }
        catch (error) { message(error instanceof Error ? error.message : String(error), true); }
      };
      welcome.append(start); body.append(welcome); return;
    }
    const summary = el('div', 'finance-summary'), balance = balances(finance);
    const total = el('div', 'finance-total'), sum = [...balance.values()].reduce((sum, cents) => sum + cents, 0);
    const entry = el('div', 'finance-entry');
    for (const [label, kind, symbol, key] of [['Expense', 'expense', 'minus', 'E'], ['Income', 'income', 'plus', 'I'], ['Transfer', 'transfer', 'swap', 'T']] as const) { const control = action(label, () => transactionDialog(kind), kind === 'expense'); control.title = `New ${kind} (${modifierKey} ${key})`; control.setAttribute('aria-keyshortcuts', `${modifierKey === '⌘' ? 'Meta' : 'Control'}+${key}`); control.prepend(icon(symbol)); entry.append(control); }
    total.append(el('span', 'finance-account-label', 'Total balance'), el('strong', sum < 0 ? 'negative' : '', format(sum)), entry);
    const accounts = el('div', 'finance-accounts'); accounts.setAttribute('role', 'group'); accounts.setAttribute('aria-label', 'Filter transactions by account');
    for (const account of finance.accounts) {
      const cents = balance.get(account.name) ?? 0;
      if (account.archived && !cents) continue;
      const item = el('button', 'finance-account'); item.type = 'button'; item.disabled = busy; item.dataset.account = account.name; item.setAttribute('aria-pressed', String(accountFilter === account.name));
      item.append(el('span', 'finance-account-label', `${account.name}${account.archived ? ' · Archived' : ''}`), el('strong', cents < 0 ? 'negative' : '', format(cents)));
      if (getSettings().financeShowAccountNotes && account.note) item.append(el('span', 'finance-account-note', account.note));
      item.onclick = () => {
        const chosen = accountFilter !== account.name; accountFilter = chosen ? account.name : ''; page = 0; selected.clear(); render();
        if (chosen) { root.querySelector('.finance-history')?.scrollIntoView({ block: 'start' }); root.querySelector<HTMLElement>('.finance-filters input')?.focus({ preventScroll: true }); }
        else [...root.querySelectorAll<HTMLElement>('.finance-account')].find(control => control.dataset.account === account.name)?.focus({ preventScroll: true });
      };
      accounts.append(item);
    }
    summary.append(total, accounts); body.append(summary);
    const manage = el('div', 'finance-manage'); manage.append(action('Manage accounts', () => manageAccounts(() => finance!, commit, format, () => getSettings().financeDefaultAccount, setDefaultAccount)), action('Manage categories', () => manageCategories(() => finance!, commit))); body.append(manage);
    manage.append(action('Planned expenses', () => showPlannedExpenses(() => finance!, format, () => root.querySelector<HTMLButtonElement>('[aria-label="Planned expenses"]')?.focus())));
    manage.append(action('Recurring', () => showRecurring(() => finance!, commit, format, date => formatFinanceDate(date, getSettings().financeDateFormat), editRecurring, () => root.querySelector<HTMLButtonElement>('[aria-label="Recurring"]')?.focus())),
      action('Update balances', () => showBalanceUpdate(finance!, today(), commit, format, () => root.querySelector<HTMLButtonElement>('[aria-label="Update balances"]')?.focus())));
    dueSection();
    reports.refresh(busy); body.append(reports.root); budgets.refresh(busy); body.append(budgets.root);
    const filters = el('div', 'finance-filters');
    const history = el('div', 'finance-history'), list = el('div'); historyHead = el('div', 'finance-history-heading'); history.append(historyHead, filters, list);
    function redraw() {
      page = 0; selected.clear(); renderHistory(list);
      for (const item of accounts.querySelectorAll<HTMLElement>('.finance-account')) item.setAttribute('aria-pressed', String(item.dataset.account === accountFilter));
    }
    const search = el('input', 'field-input'); search.type = 'search'; search.placeholder = 'Search transactions…'; search.setAttribute('aria-label', 'Search transactions'); search.value = query; search.oninput = () => { query = search.value; redraw(); }; filters.append(search);
    function filter(label: string, values: string[], value: string, update: (value: string) => void) {
      const select = el('select', 'field-input'); select.setAttribute('aria-label', label);
      const all = el('option', '', `All ${label.toLowerCase()}`); all.value = ''; select.append(all);
      for (const value of values) { const option = el('option', '', value); option.value = value; select.append(option); }
      select.value = value; select.onchange = () => { update(select.value); redraw(); }; filters.append(select);
    }
    filter('Accounts', finance.accounts.map(account => account.name), accountFilter, value => { accountFilter = value; });
    filter('Categories', [...new Set(finance.transactions.map(row => row.category).filter(Boolean))].sort(), categoryFilter, value => { categoryFilter = value; });
    const dateStatus = el('span', 'finance-local'); dateStatus.setAttribute('role', 'status');
    for (const [label, value, update] of [['From date', from, (value: string) => { from = value; }], ['Until date', until, (value: string) => { until = value; }]] as const) {
      const wrapper = el('label', 'finance-date-label', label); const input = el('input', 'field-input'); input.type = 'date'; input.value = value; input.onchange = () => { update(input.value); dateStatus.textContent = from && until && from > until ? 'From date is after Until date.' : ''; redraw(); }; wrapper.append(input); filters.append(wrapper);
    }
    filters.append(dateStatus);
    body.append(history, el('p', 'finance-local', `Source: ${finance.sourceName} · Saved in your workspace folder · Amounts use two decimal places · Excel backups preserve the other sheets`)); renderHistory(list);
  }
  function renderHistory(root: HTMLElement) {
    if (!finance) return;
    root.replaceChildren();
    const needle = query.trim().toLocaleLowerCase();
    const dateFormat = getSettings().financeDateFormat;
    const rows = finance.transactions.filter(row => (!accountFilter || row.account === accountFilter) && (!categoryFilter || row.category === categoryFilter) && (!from || row.date >= from) && (!until || row.date <= until) && (!needle || [row.date, formatFinanceDate(row.date, dateFormat), row.account, row.category, row.subcategory, row.payee, row.note, format(row.cents)].some(value => value.toLocaleLowerCase().includes(needle)))).sort((a, b) => b.date.localeCompare(a.date));
    const available = new Set(finance.transactions.map(row => row.id));
    for (const id of selected) if (!available.has(id)) selected.delete(id);
    const pageSize = getSettings().financePageSize;
    const totalPages = Math.max(1, Math.ceil(rows.length / pageSize)); page = Math.min(page, totalPages - 1);
    const filtered = !!(needle || accountFilter || categoryFilter || from || until);
    const title = el('div', 'finance-history-title');
    const resultCount = el('span', 'finance-local', filtered ? `${rows.length.toLocaleString()} matching` : entries(rows.length)); resultCount.setAttribute('role', 'status'); resultCount.setAttribute('aria-live', 'polite');
    title.append(el('h2', '', 'Transactions'), resultCount);
    if (filtered) title.append(action('Clear filters', () => { query = accountFilter = categoryFilter = from = until = ''; page = 0; selected.clear(); render(); body.querySelector<HTMLElement>('.finance-filters input')?.focus({ preventScroll: true }); }));
    const groupLabel = el('label', 'finance-group-label', 'Group by'), group = el('select', 'field-input'); group.setAttribute('aria-label', 'Group transactions');
    for (const [value, label] of [['date', 'Date'], ['', 'No grouping']]) { const option = el('option', '', label); option.value = value; group.append(option); }
    group.value = grouping;
    group.onchange = () => { grouping = group.value === 'date' ? 'date' : ''; renderHistory(root); historyHead.querySelector<HTMLSelectElement>('[aria-label="Group transactions"]')?.focus(); };
    groupLabel.append(group); historyHead.replaceChildren(title, groupLabel);
    const totals = el('section', 'finance-ledger-summary'); totals.setAttribute('aria-label', filtered ? 'Filtered transaction totals' : 'All transaction totals');
    try {
      const summary = summarizeTransactions(rows);
      for (const [label, key] of [['Incoming', 'incoming'], ['Outgoing', 'outgoing'], ['Net', 'net']] as const) {
        const card = el('div', 'finance-ledger-total');
        card.append(el('span', 'finance-account-label', label), el('strong', summary[key] < 0 || key === 'outgoing' ? 'negative' : 'positive', format(summary[key]))); totals.append(card);
      }
    } catch (error) { const failure = el('p', 'finance-error', error instanceof Error ? error.message : 'Could not calculate transaction totals.'); failure.setAttribute('role', 'alert'); totals.append(failure); }
    const selection = el('div', 'finance-bulk-actions'); selection.setAttribute('role', 'group'); selection.setAttribute('aria-label', 'Transaction selection');
    const selectLabel = el('label', 'finance-bulk-toggle'), selectAll = el('input'); selectAll.type = 'checkbox'; selectAll.disabled = busy || !rows.length; selectAll.setAttribute('aria-label', 'Select all matching transactions');
    const count = rows.filter(row => selected.has(row.id)).length; selectAll.checked = !!rows.length && count === rows.length; selectAll.indeterminate = count > 0 && count < rows.length;
    selectAll.onchange = () => {
      const ids = transactionSelection(finance!, new Set(rows.map(row => row.id)));
      if (selectAll.checked) for (const id of ids) selected.add(id); else for (const id of ids) selected.delete(id);
      renderHistory(root); root.querySelector<HTMLInputElement>('[aria-label="Select all matching transactions"]')?.focus();
    };
    selectLabel.append(selectAll, document.createTextNode('Select all matching'));
    selection.append(selectLabel);
    const selectionCount = el('span', 'finance-local', selected.size ? `${selected.size} ${selected.size === 1 ? 'entry' : 'entries'} selected` : ''); selectionCount.setAttribute('role', 'status'); selection.append(selectionCount);
    if (selected.size) {
      selection.append(action('Edit selected transactions', () => editTransactions(() => finance!, new Set(selected), commit, () => { selected.clear(); render(); })), action('Delete selected transactions', () => void bulkRemove(new Set(selected))), action('Clear selection', () => { selected.clear(); renderHistory(root); root.querySelector<HTMLInputElement>('[aria-label="Select all matching transactions"]')?.focus(); }));
      selection.children[2].textContent = 'Edit selected'; selection.children[3].textContent = 'Delete selected';
    }
    const bar = el('div', 'finance-ledger-bar'); bar.append(selection, totals); root.append(bar);
    if (!rows.length) {
      if (balanceRows !== finance.transactions) { balanceRows = undefined; runningBalances.clear(); }
      const empty = el('p', 'finance-no-results', filtered ? 'No transactions match these filters.' : 'No transactions yet.'); empty.setAttribute('role', 'status'); root.append(empty); return;
    }
    const scroll = el('div', 'finance-table-scroll'), table = el('table', 'finance-table'), thead = el('thead'), tr = el('tr');
    if (balanceRows !== finance.transactions) {
      balanceRows = finance.transactions;
      runningBalances = balancesAfterTransactions(balanceRows);
    }
    for (const title of ['Select', 'Date', 'Description', 'Account', 'Category', 'Amount', 'Balance after', 'Actions']) { const th = el('th', title === 'Amount' || title === 'Balance after' ? 'finance-amount' : '', title); th.scope = 'col'; if (title === 'Select' || title === 'Actions') th.replaceChildren(el('span', 'visually-hidden', title)); if (title === 'Balance after') th.title = 'Account balance after this entry in date order. Same-day entries follow stored ledger order. Includes transactions outside these filters.'; tr.append(th); } thead.append(tr); table.append(thead);
    const pageRows = rows.slice(page * pageSize, page * pageSize + pageSize), visible = new Set(pageRows.map(row => row.id));
    const groups = grouping ? groupTransactionsByDate(rows).filter(item => item.rows.some(row => visible.has(row.id))) : [{ date: '', rows: pageRows }];
    for (const group of groups) {
      const tbody = el('tbody');
      const shown = group.rows.filter(row => visible.has(row.id));
      if (grouping) {
        tbody.dataset.date = group.date;
        const header = el('tr', 'finance-date-group'), cell = el('th'); cell.colSpan = 8; cell.scope = 'rowgroup';
        const heading = el('div', 'finance-date-heading'), title = el('span', 'finance-date-title');
        title.append(el('strong', '', formatFinanceDate(group.date, dateFormat)), el('span', 'finance-local', shown.length === group.rows.length ? entries(group.rows.length) : `${shown.length.toLocaleString()} of ${group.rows.length.toLocaleString()} entries shown`));
        const total = el('span', 'finance-date-total');
        try { const net = summarizeTransactions(group.rows).net; total.textContent = `Net ${format(net)}${shown.length < group.rows.length ? ' · full date' : ''}`; if (net > 0) total.classList.add('positive'); }
        catch { total.textContent = 'Total exceeds supported range'; }
        heading.append(title, total); cell.append(heading); header.append(cell); tbody.append(header);
      }
      for (const row of shown) {
        const tr = el('tr'); tr.dataset.transactionId = row.id;
        tr.classList.toggle('is-selected', selected.has(row.id));
        const selectionCell = el('td', 'finance-selection-cell'), checkbox = el('input'); checkbox.type = 'checkbox'; checkbox.checked = selected.has(row.id); checkbox.disabled = busy; checkbox.dataset.transactionId = row.id; checkbox.setAttribute('aria-label', `Select ${row.payee || row.note || 'transaction'} on ${row.date}`);
        checkbox.onchange = () => { for (const id of transactionSelection(finance!, new Set([row.id]))) { if (checkbox.checked) selected.add(id); else selected.delete(id); } renderHistory(root); root.querySelector<HTMLInputElement>(`input[data-transaction-id="${CSS.escape(row.id)}"]`)?.focus(); };
        selectionCell.append(checkbox); tr.append(selectionCell);
        const values = [formatFinanceDate(row.date, getSettings().financeDateFormat), row.payee || row.note || 'Transaction', row.account, [row.category, row.subcategory].filter(Boolean).join(' / '), format(row.cents)];
        values.forEach((value, index) => { const td = el('td', index === 4 ? `finance-amount${row.cents < 0 ? '' : ' positive'}` : index === 0 ? 'finance-date' : '', value); td.dataset.label = ['Date', 'Description', 'Account', 'Category', 'Amount'][index]; if (index === 3) td.dataset.context = [grouping ? '' : values[0], row.account, value && ' '].filter(Boolean).join(' · ').trimEnd(); if (index === 1 && row.payee && row.note) td.append(el('small', 'finance-row-note', row.note)); if (index === 1 && row.transferId) td.append(el('small', 'finance-row-note', 'Linked transfer')); tr.append(td); });
        const remaining = runningBalances.get(row.id), balanceCell = el('td', `finance-amount finance-running-balance${remaining !== null && remaining !== undefined && remaining < 0 ? ' negative' : ''}`, remaining === null || remaining === undefined ? 'Out of range' : format(remaining)); balanceCell.dataset.label = 'Balance after'; tr.append(balanceCell);
        const actions = el('td', 'finance-row-actions');
        const kind = row.transferId ? 'transfer' : row.cents < 0 ? 'expense' : 'income';
        actions.append(iconAction('Edit', 'edit', () => transactionDialog(kind, row)), iconAction('Repeat', 'copy', () => transactionDialog(kind, row, true)), iconAction('Delete', 'trash', () => void remove(row))); tr.append(actions); tbody.append(tr);
      }
      table.append(tbody);
    }
    scroll.append(table); root.append(scroll);
    const pagination = el('div', 'finance-pagination'); pagination.setAttribute('role', 'group'); pagination.setAttribute('aria-label', 'Transaction pages');
    const turnPage = (step: number, direction: 'previous' | 'next') => { page += step; renderHistory(root); const control = root.querySelector<HTMLButtonElement>(`[data-page-direction="${direction}"]`); if (control && !control.disabled) control.focus(); else historyHead.querySelector<HTMLSelectElement>('[aria-label="Group transactions"]')?.focus(); };
    const previous = action(`Previous page, page ${page + 1} of ${totalPages}`, () => turnPage(-1, 'previous')), next = action(`Next page, page ${page + 1} of ${totalPages}`, () => turnPage(1, 'next'));
    previous.textContent = 'Previous'; previous.dataset.pageDirection = 'previous'; previous.disabled = page === 0;
    next.textContent = 'Next'; next.dataset.pageDirection = 'next'; next.disabled = page >= totalPages - 1;
    pagination.append(el('span', 'finance-ledger-scope', 'Totals include transfers and opening balances'), previous, el('span', '', `Page ${page + 1} of ${totalPages}`), next); root.append(pagination);
  }
  async function bulkRemove(ids: Set<string>) {
    if (!finance || busy) return;
    const count = transactionSelection(finance, ids).size;
    const confirmed = await askDialog({ title: `Delete ${count} selected ${count === 1 ? 'entry' : 'entries'}?`, description: 'Linked transfers include both account entries, even when one is outside the filter. All selected entries will be deleted and balances recalculated.', submit: 'Delete selected', danger: true });
    try { if (confirmed && finance && await commitRemoval(removeTransactions(finance, ids))) { selected.clear(); render(); root.querySelector<HTMLInputElement>('[aria-label="Search transactions"]')?.focus(); } }
    catch (error) { message(error instanceof Error ? error.message : 'Could not delete selected transactions.', true); }
  }
  render();
  async function open() {
    if (loadError) message('Opening Finance…');
    try { finance = await loadFinance(); loadError = false; message(''); }
    catch (error) { loadError = true; message(error instanceof Error ? error.message : String(error), true); }
    loaded = true; render();
  }
  void open();
  return { show() { root.hidden = false; render(); }, hide() { root.hidden = true; }, refresh() { render(); }, async reload() { if (busy) throw new Error('Wait for Finance to finish saving.'); finance = await loadFinance(); selected.clear(); if (loadError) message(''); loadError = false; render(); }, isBusy() { return busy; }, newEntry(kind: 'expense' | 'income' | 'transfer') { transactionDialog(kind); }, accounts() { return finance?.accounts.filter(account => !account.archived).map(account => account.name) ?? []; }, focusSearch() { root.querySelector<HTMLInputElement>('input[type="search"]')?.focus(); } };
}
