import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mockIPC } from '@tauri-apps/api/mocks';
import { storage, validateWorkspace } from '../src/storage/storage.ts';
import { loadFinance, persistFinance } from '../src/finance/storage.ts';
import { batchLine, compactLog, parseLogs, replayFinance } from '../src/finance/log.ts';
import { preserveWorkspaceEdits } from '../src/desktop/platform.ts';

const directory = new URL('./fixtures/file-storage/', import.meta.url);
const read = name => readFileSync(new URL(name, directory), 'utf8');
const manifest = JSON.parse(read('workspace.json'));
const workspace = structuredClone(manifest.workspace);
for (const [id, node] of Object.entries(workspace.nodes)) {
  if (node.type === 'note') node.markdown = read(manifest.paths[id]);
}
const logs = ['log-desktop-a.jsonl', 'log-mobile-b.jsonl'].map(name => ({ name, text: read(name) }));
const expected = JSON.parse(read('expected-finance.json'));

test('shared file fixtures preserve note IDs, hierarchy, settings and database Markdown', () => {
  const loaded = validateWorkspace(workspace);
  assert.deepEqual(JSON.parse(JSON.stringify(loaded)), workspace);
  assert.match(loaded.nodes.overview.markdown, /```noter-database\n/);
  assert.equal(loaded.settings.fontSize, 18.5);
  assert.equal(loaded.settings.autosaveDelay, 650.5);
});

test('both device logs produce the shared Finance state regardless of file order', () => {
  for (const files of [logs, [...logs].reverse()]) {
    assert.deepEqual(replayFinance(parseLogs(files, 'desktop-a').batches), expected);
  }
  const initial = logs[0].text.split('\n')[0];
  assert.throws(() => parseLogs([{ name: 'bad.jsonl', text: initial.replace('1000.0', '9007199254740992') + '\n' }], 'desktop-a'));
  assert.throws(() => batchLine('desktop-a', Number.MAX_SAFE_INTEGER, 3, []), /supported range/);
  assert.throws(() => batchLine('desktop-a', 1002, Number.MAX_SAFE_INTEGER + 1, []), /supported range/);
  assert.equal(parseLogs([{ name: 'log-desktop-a.jsonl', text: logs[0].text + '{"v":1' }], 'desktop-a').ownNeedsNewline, true);
  assert.throws(() => parseLogs([{ name: 'log-desktop-a.jsonl', text: logs[0].text + '{"v":1\n' }], 'desktop-a'), /invalid data/);
});

test('compacting a Finance log keeps the data, merges with unseen logs and tolerates an old copy', () => {
  let seed = 11, compactions = 0;
  const random = limit => { seed = (seed * 1103515245 + 12345) % 2147483648; return Math.floor(seed / 65536) % limit; };
  const byId = state => state && { ...state, data: { ...state.data, transactions: state.data.transactions.toSorted((a, b) => a.id < b.id ? -1 : 1) } };
  const read = files => replayFinance(parseLogs(files, 'a').batches);
  for (let round = 0; round < 150; round++) {
    const text = { a: '', b: '' }, seq = { a: 0, b: 0 };
    for (let ts = 1; ts <= 80; ts++) {
      const dev = random(6) ? 'a' : 'b', id = `t${random(5)}`, ops = [];
      if (ts === 1 || !random(60)) ops.push({ k: 'reset' }, { k: 'meta', key: 'accounts', value: [{ name: 'Cash', note: '' }] });
      ops.push({ k: 'tx', id, tx: random(5) ? { id, date: '2026-10-01', cents: ts, account: 'Cash', category: '', subcategory: '', payee: `p${ts}`, note: '' } : null });
      if (!random(8)) ops.push({ k: 'meta', key: 'categories', value: [`c${ts}`] });
      text[dev] += `${JSON.stringify({ v: 1, ts, dev, seq: ++seq[dev], ops })}\n`;
    }
    const own = { name: 'log-a.jsonl', text: text.a }, other = { name: 'log-b.jsonl', text: text.b };
    for (const known of [[own], [own, other]]) {
      const parsed = parseLogs(known, 'a'), result = compactLog(known, parsed, 'a', 0);
      if (!result) continue;
      compactions++;
      const compacted = { name: own.name, text: result.text };
      assert.deepEqual(read(known.map(file => file === own ? compacted : file)), read(known));
      assert.deepEqual(byId(read([compacted, other])), byId(read([own, other])), 'a log that arrives later merges the same way');
      assert.deepEqual(byId(read([compacted, { name: 'log-a.sync-conflict.jsonl', text: own.text }, other])), byId(read([own, other])));
      const again = parseLogs([compacted], 'a');
      assert.equal(again.seq, result.seq); assert.equal(again.clock, parseLogs([own], 'a').clock);
    }
  }
  assert.ok(compactions > 200, `only ${compactions} logs were compacted`);
  const small = [{ name: 'log-a.jsonl', text: '{"v":1,"ts":1,"dev":"a","seq":1,"ops":[]}\n' }];
  assert.equal(compactLog(small, parseLogs(small, 'a'), 'a'), undefined);
  const foreign = [{ name: 'log-a.jsonl', text: small[0].text + small[0].text.replace('"dev":"a"', '"dev":"old"') }];
  assert.equal(compactLog(foreign, parseLogs(foreign, 'a'), 'a', 0), undefined, 'lines from another device are never dropped');
});

test('desktop persists through native files and appends only the changed Finance record', async () => {
  globalThis.window = { crypto: globalThis.crypto };
  // Browser persistence must never be touched by the native storage adapters.
  const unavailable = new Proxy({}, { get() { throw new Error('Browser storage must not be used'); } });
  globalThis.localStorage = unavailable;
  globalThis.indexedDB = unavailable;
  let savedWorkspace, workspaceWrites = 0;
  let failAfterAppend = false;
  const diskLogs = structuredClone(logs), appended = [];
  mockIPC((command, args) => {
    if (command === 'load_workspace') return { workspace, revision: 'notes-1', path: 'synthetic-vault' };
    if (command === 'save_workspace') { savedWorkspace = args.workspace; workspaceWrites++; return 'notes-2'; }
    if (command === 'load_finance') return { logs: diskLogs, legacy: null, template: null, revision: 'finance-1', device: 'test-install' };
    if (command === 'append_finance') {
      appended.push(args);
      diskLogs.push({ name: 'log-test-install.jsonl', text: args.line });
      if (failAfterAppend) throw new Error('Synthetic acknowledgement failure');
      return 'finance-2';
    }
    throw new Error(`Unexpected native command: ${command}`);
  });
  assert.deepEqual(JSON.parse(JSON.stringify((await storage.load()).workspace)), workspace);
  await storage.save(workspace);
  assert.equal(workspaceWrites, 0, 'Unchanged workspace does not rewrite synced files');
  const edited = structuredClone(workspace); edited.nodes.inbox.markdown += '\nSynthetic saved edit\n';
  await Promise.all([storage.save(edited), storage.save(structuredClone(edited))]);
  assert.deepEqual(savedWorkspace, edited);
  assert.equal(workspaceWrites, 1, 'Queued duplicate saves wait for acknowledgement and skip redundant writes');
  await storage.save(Object.fromEntries(Object.entries(edited).reverse()));
  assert.equal(workspaceWrites, 1, 'JSON key order does not trigger a synced write');
  const finance = await loadFinance();
  const next = { ...finance, transactions: finance.transactions.map(row => row.id === 'meal' ? { ...row, cents: -1300 } : row) };
  await persistFinance(next);
  assert.equal(appended.length, 1);
  const ops = JSON.parse(appended[0].line).ops;
  assert.equal(ops.length, 1);
  assert.equal(ops[0].id, 'meal');
  assert.equal(ops[0].tx.cents, -1300);
  assert.equal(appended[0].template, null);
  await persistFinance(next);
  assert.equal(appended.length, 1);
  const reloaded = await loadFinance();
  assert.deepEqual(reloaded.transactions, next.transactions);
  failAfterAppend = true;
  const uncertain = { ...reloaded, transactions: reloaded.transactions.map(row => row.id === 'income' ? { ...row, cents: 10001 } : row) };
  await assert.rejects(persistFinance(uncertain), /Reload Finance/);
  await assert.rejects(persistFinance(next), /Reload Finance/);
  assert.equal(appended.length, 2);
  failAfterAppend = false;
  assert.deepEqual((await loadFinance()).transactions, uncertain.transactions);
});

test('opening Finance compacts a large own log, and the next save continues from it', async () => {
  const finance = replayFinance(parseLogs(logs, 'test-install').batches).data;
  const meal = finance.transactions.find(row => row.id === 'meal');
  let own = '';
  for (let seq = 1; seq <= 2000; seq++) own += `${JSON.stringify({ v: 1, ts: 2000 + seq, dev: 'test-install', seq, ops: [{ k: 'tx', id: 'meal', tx: { ...meal, cents: -seq } }] })}\n`;
  const calls = [];
  let refuse = true;
  mockIPC((command, args) => {
    if (command === 'load_finance') return { logs: [...logs, { name: 'log-test-install.jsonl', text: own }], legacy: null, template: null, revision: 'finance-1', device: 'test-install' };
    calls.push({ command, args });
    if (command === 'compact_finance') { if (refuse) throw new Error('Synthetic refusal'); own = args.text; return 'compacted'; }
    if (command === 'append_finance') { own += args.line; return 'finance-2'; }
    throw new Error(`Unexpected native command: ${command}`);
  });
  assert.equal((await loadFinance()).transactions.find(row => row.id === 'meal').cents, -2000, 'a refused compaction still opens Finance');
  refuse = false;
  const loaded = await loadFinance();
  assert.equal(loaded.transactions.find(row => row.id === 'meal').cents, -2000);
  assert.ok(own.length < 1000);
  await persistFinance({ ...loaded, transactions: loaded.transactions.map(row => row.id === 'meal' ? { ...row, cents: -5 } : row) });
  assert.deepEqual(calls.map(call => call.command), ['compact_finance', 'compact_finance', 'append_finance']);
  assert.equal(calls[2].args.expectedOwnLog, 'compacted');
  assert.equal(JSON.parse(calls[2].args.line).seq, 2001);
  assert.equal((await loadFinance()).transactions.find(row => row.id === 'meal').cents, -5);
  assert.equal(calls.length, 3, 'a compacted log is not rewritten again');
});

test('conflict recovery compares against the last acknowledged snapshot after a failed save', async () => {
  globalThis.window = { crypto: globalThis.crypto };
  let failSave = false, preserved;
  mockIPC((command, args) => {
    if (command === 'load_workspace') return { workspace: structuredClone(workspace), revision: 'base', path: 'synthetic-vault' };
    if (command === 'save_workspace') { if (failSave) throw new Error('SYNC_CONFLICT'); return 'saved'; }
    if (command === 'preserve_workspace_edits') { preserved = structuredClone(args); return { snapshot: '.noter/recovery/test/workspace.json', folder: 'Recovered edits test', notes: 1 }; }
    throw new Error(`Unexpected native command: ${command}`);
  });
  const current = (await storage.load()).workspace;
  current.nodes.inbox.markdown = 'Acknowledged edit\n';
  await storage.save(current);
  const acknowledged = structuredClone(current);
  current.nodes.inbox.markdown = 'Unsaved edit\n';
  failSave = true;
  await assert.rejects(storage.save(current), /SYNC_CONFLICT/);
  const recovery = await preserveWorkspaceEdits(current);
  assert.deepEqual(preserved.base, acknowledged);
  assert.deepEqual(preserved.workspace, JSON.parse(JSON.stringify(current)));
  assert.equal(recovery.notes, 1);
  assert.equal(current.nodes.inbox.markdown, 'Unsaved edit\n');
});
