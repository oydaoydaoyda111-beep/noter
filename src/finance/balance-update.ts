import { registerCategory } from './categories.ts';
import { balances, saveTransaction, type Finance } from './model.ts';

export const correctionCategory = 'Balance regulation';

/** Adds one entry per account whose real balance differs from the recorded one. */
export function correctBalances(finance: Finance, real: Map<string, number>, date: string): Finance {
  const current = balances(finance);
  let next = finance;
  for (const [account, cents] of real) {
    const difference = cents - (current.get(account) ?? 0);
    if (difference) next = saveTransaction(next, { id: crypto.randomUUID(), date, cents: difference, account, category: correctionCategory, subcategory: '', payee: 'Balance update', note: '' });
  }
  if (next === finance) throw new Error('Enter a balance that differs from the recorded one.');
  return registerCategory(next, correctionCategory);
}
