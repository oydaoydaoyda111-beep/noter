import { bookmark, restoreBookmark, type Bookmark } from './selection';

interface Snapshot { html: string; selection: Bookmark | null; }

export function createHistory(root: HTMLElement, onChange: () => void) {
  const undo: Snapshot[] = [];
  const redo: Snapshot[] = [];
  // Undo steps of recently open notes, so switching tabs does not lose them.
  const parked = new Map<string, { undo: Snapshot[]; redo: Snapshot[]; markdown: string }>();
  let lastEdit = 0;
  const snapshot = (): Snapshot => ({ html: root.innerHTML, selection: bookmark(root) });
  const restore = (entry: Snapshot) => {
    root.innerHTML = entry.html;
    root.focus(); restoreBookmark(root, entry.selection); onChange();
    lastEdit = 0;
  };
  return {
    record(force = false) {
      const now = Date.now();
      if (force || now - lastEdit > 600) {
        undo.push(snapshot());
        if (undo.length > 100) undo.shift();
      }
      redo.length = 0;
      lastEdit = now;
    },
    undo() {
      const previous = undo.pop();
      if (!previous) return;
      redo.push(snapshot()); restore(previous);
    },
    redo() {
      const next = redo.pop();
      if (!next) return;
      undo.push(snapshot()); restore(next);
    },
    park(id: string, markdown: string) {
      parked.delete(id);
      if (!undo.length && !redo.length) return;
      parked.set(id, { undo: [...undo], redo: [...redo], markdown });
      if (parked.size > 10) parked.delete(parked.keys().next().value!);
    },
    /** Steps are only valid for the text they were recorded on; synced changes start a new history. */
    open(id: string | null, markdown: string) {
      const saved = id ? parked.get(id) : undefined;
      const usable = saved?.markdown === markdown ? saved : undefined;
      undo.splice(0, undo.length, ...usable?.undo ?? []); redo.splice(0, redo.length, ...usable?.redo ?? []); lastEdit = 0;
      if (id) parked.delete(id);
    },
    reset() { undo.length = 0; redo.length = 0; parked.clear(); lastEdit = 0; },
  };
}
