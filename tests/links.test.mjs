import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createStore } from '../src/state/workspace.ts';
import { backlinks, rebaseLinks } from '../src/state/links.ts';

function workspace() {
  const node = (id, name, parentId, rest) => [id, { id, name, parentId, createdAt: 1, updatedAt: 1, ...rest }];
  const note = (id, name, parentId, markdown) => node(id, name, parentId, { type: 'note', markdown });
  return createStore({
    version: 1, rootIds: ['work', 'home', 'index'], openTabs: ['index'], activeNoteId: 'index', collapsedFolders: ['work', 'home'], settings: {},
    nodes: Object.fromEntries([
      node('work', 'Work', null, { type: 'folder', children: ['plan', 'sub'] }), node('sub', 'Sub', 'work', { type: 'folder', children: ['deep'] }),
      node('home', 'Home', null, { type: 'folder', children: ['plan2'] }),
      note('plan', 'Plan', 'work', '![p](../attachments/a.png) [d](Sub/Deep.md)'), note('deep', 'Deep', 'sub', '![x](../../attachments/b.png) [up](../Plan.md)'),
      note('plan2', 'Plan', 'home', 'Home plan'),
      note('index', 'Index', null, 'See [[Deep]], [[deep#Part|label]], [[Work/Plan]], [[Missing]].\n| [[Deep\\|cell]] |\n`[[Deep]]` \\[[Deep]]\n```\n[[Deep]]\n```\n[[Deep]]'),
    ]),
  });
}
const text = (store, id) => store.workspace.nodes[id].markdown;

test('Renaming a note updates its links and leaves code, escapes and other links alone', () => {
  const store = workspace(), events = [];
  store.subscribe(change => events.push(change));
  store.rename('deep', 'Notes');
  assert.equal(text(store, 'index'), 'See [[Notes]], [[Notes#Part|label]], [[Work/Plan]], [[Missing]].\n| [[Notes\\|cell]] |\n`[[Deep]]` \\[[Deep]]\n```\n[[Deep]]\n```\n[[Notes]]');
  assert.deepEqual(events, ['structure', 'relinked']);
  store.rename('deep', 'Notes [1]');
  assert.match(text(store, 'index'), /^See \[\[Notes\]\]/, 'a name that links cannot contain keeps the old link');
});

test('Path links follow folder renames, and ambiguous names become paths', () => {
  const store = workspace();
  store.rename('work', 'Office');
  assert.match(text(store, 'index'), /\[\[Office\/Plan\]\]/);
  store.rename('deep', 'Plan');
  assert.match(text(store, 'index'), /^See \[\[Office\/Sub\/Plan\]\]/);
});

test('Moving notes and folders updates the tree, links, images and relative paths', () => {
  const store = workspace();
  store.move('plan', 'home');
  assert.equal(store.workspace.nodes.plan.name, 'Plan 2', 'names stay unique in the new folder');
  assert.deepEqual(store.workspace.nodes.work.children, ['sub']);
  assert.deepEqual(store.workspace.nodes.home.children, ['plan2', 'plan']);
  assert.match(text(store, 'index'), /\[\[Home\/Plan 2\]\]/);
  assert.equal(text(store, 'plan'), '![p](../attachments/a.png) [d](../Work/Sub/Deep.md)');
  store.move('sub', null);
  assert.equal(text(store, 'deep'), '![x](../attachments/b.png) [up](../Home/Plan%202.md)', 'links follow notes that moved earlier');
  store.move('home', 'sub');
  store.move('sub', 'home');
  assert.equal(store.workspace.nodes.sub.parentId, null, 'a folder cannot move into itself');
});

test('Relative links are rebased without touching addresses, anchors, code or files moved along', () => {
  assert.equal(rebaseLinks('[a](https://x.y) [b](#top) [c](/abs) `[d](e.md)` ![f](<my file.png>)', [], ['A']), '[a](https://x.y) [b](#top) [c](/abs) `[d](e.md)` ![f](<../my file.png>)');
  assert.equal(rebaseLinks('[a](b.md#h) [out](../../x.md)', ['One two'], []), '[a](One%20two/b.md#h) [out](../../x.md)');
  assert.equal(rebaseLinks('[in](Sub/b.md) ![pic](p.png) [out](../c.md)', ['A'], ['B', 'A'], path => path.join('/') === 'A/Sub/b.md' ? ['B', ...path] : undefined), '[in](Sub/b.md) ![pic](../../A/p.png) [out](../../c.md)');
});

test('File links in other notes follow renamed and moved notes, and files left behind stay reachable', () => {
  const store = workspace();
  const index = '[a](Work/Plan.md#Part) [b](<work/plan.md> "t") [c](Work/Missing.md) `[d](Work/Plan.md)` ![i](attachments/a.png)';
  store.workspace.nodes.index.markdown = index; store.workspace.nodes.plan.markdown = '![near](p.png) [d](Sub/Deep.md)';
  store.rename('plan', 'My plan: v2');
  assert.equal(text(store, 'index'), index.replace('Work/Plan.md#Part', 'Work/My%20plan_%20v2.md#Part').replace('<work/plan.md>', '<Work/My plan_ v2.md>'));
  store.rename('work', 'Office');
  assert.match(text(store, 'index'), /^\[a\]\(Office\/My%20plan_%20v2\.md#Part\) .*\[c\]\(Work\/Missing\.md\)/);
  assert.equal(text(store, 'plan'), '![near](../Work/p.png) [d](Sub/Deep.md)', 'only notes move with a folder');
  const before = text(store, 'index');
  store.rename('work', 'office');
  assert.equal(text(store, 'index'), before, 'a case-only change keeps links that still work');
  store.move('index', 'home');
  assert.match(text(store, 'index'), /^\[a\]\(\.\.\/office\/My%20plan_%20v2\.md#Part\)/);
});

test('Backlinks list the notes whose links open the note, not links in code', () => {
  const store = workspace(), nodes = store.workspace.nodes;
  nodes.plan.markdown = '| a | [[Deep\\|cell]] |'; nodes.plan2.markdown = '`[[Deep]]`\n```\n[[Deep]]\n```'; nodes.index.markdown = 'x\n- [ ] see [[Work/Sub/Deep#Part|that]] now';
  assert.deepEqual(backlinks(nodes, 'deep'), [{ id: 'index', name: 'Index', context: 'see that now' }, { id: 'plan', name: 'Plan', context: '| a | cell |' }]);
  nodes.index.markdown = '[[Home/Plan]]';
  assert.equal(backlinks(nodes, 'plan2').length, 1);
  nodes.home.name = 'My home'; nodes.plan2.markdown = '`[a](../Work/Plan.md)` ![b](../Work/Plan.md)'; nodes.index.markdown = '1. Go [**up**](<Work/plan.md#Part> "t") and [x](https://y.z/Plan.md)';
  assert.deepEqual(backlinks(nodes, 'plan'), [{ id: 'deep', name: 'Deep', context: '![x](../../attachments/b.png) up' }, { id: 'index', name: 'Index', context: 'Go **up** and [x](https://y.z/Plan.md)' }]);
  nodes.index.markdown = '[h](My%20home/Plan.md)'; assert.equal(backlinks(nodes, 'plan2').length, 1);
});
