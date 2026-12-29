import { validateTransaction, type Finance, type Transaction } from './model.ts';

export const repeats = { week: 'Every week', twoWeeks: 'Every 2 weeks', month: 'Every month', year: 'Every year' } as const;
export type Repeat = keyof typeof repeats;
/** An entry that comes back. `start` sets the day it repeats on; `next` is the first date not added or skipped yet. */
export interface Recurring {
  id: string; kind: 'expense' | 'income' | 'transfer'; cents: number; account: string; to: string;
  category: string; subcategory: string; payee: string; note: string; every: Repeat; start: string; next: string;
}

const validDate = (date: unknown) => typeof date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(date) && !Number.isNaN(Date.parse(`${date}T00:00:00Z`)) && new Date(`${date}T00:00:00Z`).toISOString().slice(0, 10) === date;

export function validateRecurring(value: unknown): asserts value is Recurring[] {
  const ids = new Set<string>();
  if (!Array.isArray(value)) throw new Error('Recurring entries contain invalid data.');
  for (const rule of value as Recurring[]) {
    if (!rule || !['id', 'account', 'to', 'category', 'subcategory', 'payee', 'note'].every(key => typeof rule[key as keyof Recurring] === 'string') || !rule.id || ids.has(rule.id) || !rule.account
      || !['expense', 'income', 'transfer'].includes(rule.kind) || (rule.kind === 'transfer' ? !rule.to || rule.to === rule.account : rule.to !== '')
      || !Number.isSafeInteger(rule.cents) || rule.cents <= 0 || !Object.hasOwn(repeats, rule.every) || !validDate(rule.start) || !validDate(rule.next)) throw new Error('Recurring entries contain invalid data.');
    ids.add(rule.id);
  }
}

function occurrence({ start, every }: Pick<Recurring, 'start' | 'every'>, index: number): string {
  const date = new Date(`${start}T00:00:00Z`);
  if (every === 'week' || every === 'twoWeeks') date.setUTCDate(date.getUTCDate() + index * (every === 'week' ? 7 : 14));
  else {
    // Shorter months use their last day, and later months return to the original day.
    const day = date.getUTCDate();
    date.setUTCMonth(date.getUTCMonth() + index * (every === 'month' ? 1 : 12) + 1, 0);
    date.setUTCDate(Math.min(day, date.getUTCDate()));
  }
  return date.toISOString().slice(0, 10);
}

/** The first date of the schedule after `date`. */
export function nextDate(rule: Pick<Recurring, 'start' | 'every'>, date: string): string {
  let index = 0, result = rule.start;
  while (result <= date) result = occurrence(rule, ++index);
  return result;
}

// The ID comes from the rule and the date, so adding the same entry on two devices cannot create it twice.
const entryId = (rule: Recurring, date: string) => `recurring-${rule.id}-${date}`;

export interface Due { rule: Recurring; dates: string[] }
export function dueEntries(finance: Finance, today: string): Due[] {
  const rules = (finance.recurring ?? []).filter(rule => rule.next <= today);
  if (!rules.length) return [];
  const ids = new Set(finance.transactions.map(row => row.id));
  return rules.map(rule => {
    const dates: string[] = [];
    for (let index = 0, date = rule.start; date <= today; date = occurrence(rule, ++index)) if (date >= rule.next && !ids.has(entryId(rule, date))) dates.push(date);
    return { rule, dates };
  }).filter(due => due.dates.length).sort((a, b) => a.dates[0] < b.dates[0] ? -1 : a.dates[0] > b.dates[0] ? 1 : 0);
}

function entries(finance: Finance, rule: Recurring, date: string): Transaction[] {
  const id = entryId(rule, date);
  const row: Transaction = { id, date, cents: rule.kind === 'income' ? rule.cents : -rule.cents, account: rule.account, category: rule.category, subcategory: rule.subcategory, payee: rule.payee, note: rule.note };
  const rows = rule.kind === 'transfer' ? [{ ...row, transferId: id }, { ...row, id: `${id}-to`, account: rule.to, cents: rule.cents, transferId: id }] : [row];
  for (const item of rows) validateTransaction(finance, item);
  return rows;
}

const advance = (rule: Recurring, date: string): Recurring => ({ ...rule, next: nextDate(rule, date) });

export function addDue(finance: Finance, due: Due[]): Finance {
  const last = new Map(due.map(({ rule, dates }) => [rule.id, dates[dates.length - 1]]));
  return {
    ...finance, transactions: [...finance.transactions, ...due.flatMap(({ rule, dates }) => dates.flatMap(date => entries(finance, rule, date)))],
    recurring: finance.recurring!.map(rule => last.has(rule.id) ? advance(rule, last.get(rule.id)!) : rule),
  };
}

export function skipDue(finance: Finance, { rule, dates }: Due): Finance {
  return { ...finance, recurring: finance.recurring!.map(item => item.id === rule.id ? advance(item, dates[0]) : item) };
}

export function saveRecurring(finance: Finance, rule: Recurring): Finance {
  validateRecurring([rule]);
  entries(finance, rule, rule.next);
  const rules = finance.recurring ?? [];
  return { ...finance, recurring: rules.some(item => item.id === rule.id) ? rules.map(item => item.id === rule.id ? rule : item) : [...rules, rule] };
}
