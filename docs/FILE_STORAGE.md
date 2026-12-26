# Shared desktop and Android file storage

The selected workspace folder is the source of truth on both platforms. There is no browser workspace, hosted database, or platform-specific copy of the notes/Finance data. Sync the whole folder, including `.noter`. Device folder selections, installation identities, last-used section, and Android recovery journals stay outside that folder.

## Workspace v1

- Notes are UTF-8 Markdown files; directories represent folders. Writers save UTF-8 without a byte-order mark. Both readers also accept a UTF-8 BOM and BOM-marked UTF-16LE/BE, which Windows tools write, and keep those bytes until the note is edited.
- Paths are unique ignoring letter case. Both apps match manifest paths to files ignoring case, so an external case-only rename keeps its note ID, and they never write then delete for a case-only change, because case-insensitive volumes resolve both spellings to the same file. The desktop renames in place; Android renames through a temporary name with a private journal, so an interrupted rename is restored.
- `.noter/workspace.json` is a JSON object with `workspace` and `paths`.
- `workspace.version` is `1`. Nodes are keyed by stable IDs and contain `id`, `type`, `name`, `parentId`, `createdAt`, and `updatedAt`; folders also contain ordered `children` IDs.
- `paths` maps those IDs to relative paths with `/` separators. The manifest omits note bodies; `.md` files contain the actual Markdown.
- `rootIds`, `openTabs`, `activeNoteId`, `collapsedFolders`, and settings preserve their current v1 meaning on both clients. Font size and autosave delay may be fractional; enumerated numeric settings must match a supported choice exactly.
- `openTabs`, `activeNoteId` and `collapsedFolders` are only a starting point for a device without its own view state. Each device keeps its tabs, active note and collapsed folders privately (desktop `view.json` in app settings, Android preferences). Writers keep the published values, and each node's published `createdAt`/`updatedAt`, so opening notes and editing text never rewrite the manifest. It changes only when notes or folders are added, renamed, moved, reordered or deleted, or settings change. A workspace without published tabs or folder state takes the saving device's as its starting point.
- Both apps edit version 1 databases inside fenced `noter-database` JSON blocks. Android retains row/property/view IDs, unknown JSON fields, option colors, hidden columns and widths while replacing only the selected block's JSON payload. Surrounding Markdown and fence markers are preserved. Unsupported or malformed blocks remain available in the Markdown editor.
- External changes are checked before saving and never overwritten. A save carries the workspace the device last loaded or saved (its base). If synced files changed since then, the save merges per note. Notes this device did not edit keep their incoming text. Each note it edited is written only if the file still matches the base, otherwise the save reports a conflict naming that note. Added, renamed, moved or deleted notes are saved only while the shared tree still matches the base. The returned revision then differs from the disk, so the device loads incoming changes once it has no unsaved edits, without resetting an open note whose text did not change.
- Content edits keep one recoverable copy per note in `.noter/trash` every ten minutes, not one per autosave. Renames and deletions always keep a copy. Opening a workspace deletes `<timestamp>-<uuid>` folders older than 30 days from `.noter/trash` and `.noter/recovery`; single files there, such as copies of a repaired Finance log, stay.
- A manifest path missing on disk stops loading, because the file may still be arriving. The user can open without the listed files, which removes only those entries from the manifest; a file that arrives later is added as a new note.
- Desktop reuses its verified snapshot for save comparisons and history; unchanged Markdown files are skipped. Full content checks before writes and at completion protect against incoming changes, including same-size edits with unchanged timestamps.
- Desktop sync polling checks paths, sizes and modification times every five seconds when the UI is visible and safe to reload. Note bodies are rechecked when metadata changes, on returning to the app, and after a minute without a full check. Edits preserving size and timestamps may wait for that full check; save-time verification always reads complete contents. Polling uses a worker thread and overlapping checks are skipped.
- Android polls every 15 seconds and does the full check after ten minutes. It pauses note and Finance polling when its activity stops and checks again when it starts. Pending note saves still flush in the background. Unsaved edits and open Finance dialogs keep their existing reload protection.

The shared fixture in `tests/fixtures/file-storage/workspace.json` and its Markdown siblings checks IDs, ordering, settings and database content through Rust and Android load/save/reopen paths.

`tests/fixtures/file-storage/database.json` checks all five property types, saved views, filters, sorting and view settings on desktop and Android. Both apps create, rename and delete saved views, with independent filters, sorting and column visibility. New views copy the active view; deleting a view preserves all records and properties. Android database edits share the note editor's undo/autosave path. Before applying an edit, Android compares the opened block's payload with the current note buffer; a changed or removed block rejects the save and keeps the open form's draft. Database records use ordinary note synchronization and conflict handling, rather than Finance's per-record log merge.

## Finance log v1

Each installation has its own persistent device ID and writes `.noter/finance/log-<device>.jsonl`. Every device reads all logs. Each complete line is one batch:

```json
{"v":1,"ts":1000,"dev":"example","seq":1,"ops":[{"k":"meta","key":"accounts","value":[{"name":"Cash","note":""}]}]}
```

- A batch ends with a newline. An unfinished final line is not committed.
- `ts` and `seq` are safe integers. Transaction `cents` is a signed safe integer. The inclusive supported range is `-9007199254740991` to `9007199254740991`; whole decimal/exponent JSON representations have the same meaning as integer representations.
- Operations are `reset`, `tx` (an ID and transaction, or `null` for deletion), and `meta` (a key and value). Metadata keys are `accounts`, `categories`, `categoryDefinitions`, `defaults`, `sourceName`, `templateSha256`, and optional `budgets`.
- `budgets` is an array of `{month: "YYYY-MM", category: "Food", cents: 5000}`. Limits are positive safe integer cents, unique per month/category; transfer categories cannot have budgets. Desktop tracks negative expense entries across all accounts in that month, excluding linked transfers and the reserved transfer category. Income does not consume a budget. There is no automatic rollover; both apps can copy missing limits from the previous month. Category renames follow budgets, merges add same-month limits, and category deletion removes its limits. Excel backups keep budgets in the hidden Noter metadata sheet.
- Legacy logs without budgets load unchanged. Both current apps read and edit budgets. Update Android to the reader with budget support before sharing budget-enabled logs with it: older readers reject unknown metadata keys. A transaction-only Android edit does not rewrite budgets. Budget lists use the same whole-metadata last-write-wins rule as account/category lists.
- Desktop bulk selection spans matching pages, clears on filter changes, and always includes both linked transfer entries. Bulk editing changes only checked fields and keeps amounts/IDs intact. Transfer selections allow date/payee/note changes; account/category edits require individual transfer editing. Bulk deletion removes both entries together.
- Desktop monthly reports derive calendar-month income, expenses, net income and category shares from the replayed transactions, across all accounts or one account (including archived history). Linked transfers, the reserved transfer category and categories named `Initial` after trimming/case normalization are excluded. Positive cents are income; negative cents are expenses; net income is income minus expenses. Aggregates retain integer cents and report overflow instead of rounding. Reports introduce no files, metadata keys or log writes; synced changes update them on reload.
- Replay orders batches by timestamp, device ID, and sequence. The last operation for a transaction or metadata key wins. Independent transaction edits merge; concurrent changes to the same record or whole accounts/categories list require care.
- The original workbook lives in `.noter/finance-template.xlsx`, with its fingerprint in the logs. An absent workbook is supported when Finance was started without Excel. A fingerprint mismatch blocks loading until the matching files arrive.
- Legacy `.noter/finance.json` is imported once and preserved in `.noter/trash`.
- Before repairing an unfinished own-device tail, keep the original log in `.noter/trash`; retain every completed line and append the next batch. Invalid completed lines remain an error and are never silently discarded.
- When a device loads Finance and its own log is at least 256,000 characters, it rewrites that log without the operations that its own later operations replaced. It does so only if the log shrinks to half or less and replays to exactly the same data. For each transaction it keeps the first version (which sets the row's place), the last deletion and the last version; for each metadata key the last value; after a `reset`, nothing older. Kept operations keep their timestamps. A batch that lost operations gets a new, higher `seq`, so an old copy of the log can sit beside the new one without conflicting. The line format does not change, so older app versions read compacted logs. Other devices' logs are never rewritten. The original goes to `.noter/trash/<timestamp>-<uuid>/finance/` and is deleted after 30 days like other dated folders.
- A failed append can have reached disk before acknowledgement. Both clients require reload before another edit so a committed batch's sequence is not reused.

The two synthetic device logs and `expected-finance.json` in the shared fixture directory verify replay, Unicode, transfers, account recovery, metadata and numeric compatibility on both clients.

## Planned expenses v1

Desktop stores its shared list separately in `.noter/planned-expenses.json`:

```json
{"version":1,"expenses":[{"id":"example-uuid","name":"Rent","cents":50000}]}
```

IDs are unique nonempty strings; names are nonblank text; cents are positive JS-safe integers. List order is display order. Plans do not create transactions or affect balances, budgets or reports. The dialog subtracts their total from all active-account ledger balances, including opening balances and transfers. Negative remaining amounts are permitted.

Keep this file synchronized with the workspace. Finance logs are unaffected. Android 0.3.4+ edits the same file from Finance → Planned expenses with the same checks. Both apps read plans whenever the dialog opens or Reload plans is pressed. Saves compare the full file SHA-256 against the loaded revision, preserve prior contents in `.noter/trash/planned-expenses-<time>-<uuid>.json`, and use flushed temporary-file replacement. Changed files reject saves and retain drafts. Syncthing conflict copies block editing until manually reconciled. Concurrent offline edits to this shared snapshot need manual reconciliation; there is no per-record merge. Files are limited to 1 MB. Plans are independent of workbook import/export and are not included in Excel or notes JSON backups; synchronize/back up the workspace file itself.

## Replacement and synchronization boundaries

Both apps offer **Keep edits and reload** when notes have unsaved work. Changed or renamed/moved local notes are compared with the last acknowledged workspace and copied into a new `Recovered edits <timestamp>-<uuid>/` folder with their hierarchy and Markdown intact. Incoming originals are preserved. Each recovery also writes `.noter/recovery/<timestamp>-<uuid>/workspace.json`: a v1 notes backup containing note bodies, folders, settings and deletion intent, in the same shape as desktop notes exports. Finance stays in its own logs.

Recovery files are verified before reloading; a backup failure or further typing during reload leaves the current edits in memory. Settings-only changes and deletions need only the JSON backup. Use desktop's notes backup import to restore that snapshot, or open and edit the recovered Markdown normally on either platform. Android manual reload and folder switching also protect unsaved work. These actions preserve versions for manual reconciliation; they do not merge conflicting note text automatically.

Desktop writes flush temporary files to disk before rename. Android SAF replacement uses a completed, verified `.noter-write-*.new` sibling, a preserved `.old` document, and a fsynced device-private journal. On interruption, that installation restores the old document only when the target is missing; an externally created target is preserved. Recovery never consumes another device's journal or incomplete temporary content. SAF replacement and a multi-file workspace are not single atomic transactions.

Keep `.noter-*.tmp` and `.noter-write-*` out of synchronization using each device's Syncthing ignore list. Keep `.noter/workspace.json`, Finance logs, workbook and wanted recovery snapshots included. Noter does not change existing ignore rules automatically. [Syncthing ignore syntax](https://docs.syncthing.net/users/ignoring.html).

Shared metadata can still produce Syncthing conflicts when two devices restructure notes at the same time, and same-record Finance changes use last-write-wins. The file contract does not imply conflict-free concurrent editing.
