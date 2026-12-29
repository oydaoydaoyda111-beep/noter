# Noter

A desktop and Android workspace for Markdown notes, embedded databases, and personal Finance. Both apps read and write the same local file formats in a folder you choose, ready to synchronize with Syncthing.

## Run and build

Requirements: Node.js 24, Rust through [rustup](https://rust-lang.org/tools/install/), and the [Tauri platform prerequisites](https://v2.tauri.app/start/prerequisites/): Xcode on macOS; on Windows, Visual Studio Build Tools with the **Desktop development with C++** workload and the default `x86_64-pc-windows-msvc` Rust toolchain. Windows 11 already includes WebView2.

```sh
npm ci
npm run desktop:dev
npm run desktop:build
```

`desktop:dev` starts Vite on port 1420 and launches the native app. Production builds embed the frontend and work offline without a development server. The launcher also finds Rust in `~/.cargo/bin` without requiring a shell-profile change.

Build outputs are in `src-tauri/target/release/bundle/`. On macOS `desktop:build` produces `Noter.app`; `npm run desktop:package` also creates a DMG using macOS disk-image tools without Finder automation. The local macOS build is ad-hoc signed, not notarized for public distribution.

On Windows, `desktop:build` produces a per-user installer, `src-tauri/target/release/bundle/nsis/Noter_<version>_x64-setup.exe`, which needs no administrator rights. The first build downloads the NSIS tools. The installer is unsigned, so SmartScreen may ask you to confirm it. Linux packages have not been verified. To test with the optional private workbook in PowerShell: `$env:BANK_TEST_WORKBOOK='C:\path\bank.xlsx'; npm test`.

Windows specifics: the desktop app reads notes saved as UTF-8 with a byte-order mark or as UTF-16 (the Windows PowerShell 5.1 default), keeps their bytes until you edit them, then saves UTF-8. Saves wait briefly while Syncthing or Excel holds a file open, replace notes marked read-only, and handle renames that only change letter case. A drive root such as `D:\` can be a workspace; system folders like `System Volume Information` are ignored. F5 and Ctrl+R do nothing, so they cannot reload the app; Ctrl+P opens a note by name. In Finance, Ctrl+E, Ctrl+I and Ctrl+T add an expense, income or transfer. Files dropped on the window are ignored.

```sh
npm test
npm run desktop:test
npm run build
```

`npm run dev` also launches the desktop app. Vite builds the desktop interface; opening its URL in a browser shows a retired-app notice and does not load or save a workspace. The localStorage/IndexedDB persistence paths have been removed. Existing browser data is left untouched.

For Android, open `android/` in Android Studio and run the app on your device or emulator. With a configured JDK 17 and Android SDK, `android/gradlew.bat -p android :app:assembleDebug` builds `android/app/build/outputs/apk/debug/app-debug.apk` on Windows. `:app:assembleRelease` builds the minified `android/app/build/outputs/apk/release/app-release.apk`, signed with the repository's release key (`android/noter-release.jks`). Install updates signed with that same key. If Gradle reports `Unable to establish loopback connection` on Windows, set `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=<a short folder path>`. Choose the local folder synchronized by Syncthing using Android's folder picker.

Tap the search icon in Android's Notes screen to find notes by name, content, or folder path. All, Names, Contents, and Folders filters match desktop search. Results include previews and open the note when tapped. Search includes current edits, keeps editor selection and undo when closed, and does not add index files to the synced workspace.

Desktop Finance includes monthly category budgets with spending, remaining amounts and overspending indicators. Use **Set budget** to add or edit a limit; **Copy previous month** copies missing limits. Budgets count expenses across accounts, excluding income and transfers, and are included in Excel backups. Select transaction checkboxes or **Select all matching** to edit category/subcategory, account, date, payee or note in bulk, or delete selected entries. Selection spans pages and clears when filters change. Linked transfers are selected/deleted as pairs; bulk editing supports their date, payee and note. Unchecked fields and amounts are kept.

Budget metadata uses the shared Finance JSONL logs. Android's current source reads and preserves it without budget controls; rebuild/update Android before syncing budget-enabled logs, as earlier app builds reject unknown metadata keys.

Open **Finance → Monthly reports** on desktop to choose a calendar month and account. Reports show income, expenses, net income, previous-month totals, a six-month trend and income/expense category shares. **View transactions** opens that month and account in the ledger, clearing its other filters and selection. Reports exclude linked transfers, the reserved transfer category and opening balances categorized as **Initial** (case-insensitive). Positive entries count as income; negative entries count as expenses. Reports are calculated from existing files and do not add storage or log operations. Their filters are independent of transaction and budget filters.

Tap the table icon in Android's Notes screen to create a database, or open a note containing a desktop database and tap **Open database**. Android supports table, board, and calendar views; record creation, editing, duplication and deletion; property management; search, exact property filters and sorting. Use **Database actions → Saved views** to create, rename, delete or switch views. New views copy the current layout, filters and columns. **Filters and sorting** also lets you show or hide table columns; at least one column and one saved view must remain. Changes use note autosave and Undo/Redo. **Edit Markdown** opens the original source. Desktop option colors, column widths, saved view settings and IDs are retained; color/width controls and bulk record editing remain desktop-only.

## Workspace files and Syncthing

On first launch, choose an empty folder or an existing Markdown folder. The location is remembered on that device. Change it in Settings → Workspace or File → Choose Workspace Folder.

```text
Your workspace/
  Journal/
    ✅ October 2.md
  Projects/
    Notes App.md
  .noter/
    workspace.json
    finance/
      log-<device>.jsonl
    finance-template.xlsx
    trash/
```

- Notes are UTF-8 `.md` files. Folders and emoji filenames are preserved. Filename characters unsupported on Windows are normalized when saving. Embedded Noter databases remain fenced `noter-database` JSON blocks inside their Markdown notes on both platforms; no separate database file is needed.
- `.noter/workspace.json` contains note IDs, file paths, ordering and preferences, without duplicating note content. It changes only when notes or folders are added, renamed, moved or deleted, or settings change. Open tabs and collapsed folders are kept separately on each device.
- `.noter/finance/log-<device>.jsonl` holds Finance as one append-only change log per device: accounts, category definitions, defaults, and transactions. Each installation writes only its own log to avoid competing writes during normal sync; both apps replay all logs, and the latest change wins per transaction or setting. Amounts are signed integer cents within the JavaScript safe integer range on both platforms. A former `.noter/finance.json` is migrated once and moved to `.noter/trash`.
- `.noter/finance-template.xlsx` preserves the imported workbook's other sheets and formatting for Excel exports. Import through Finance once; export `.xlsx` backups with the native save dialog. Don't edit this template directly: reimport a changed workbook through Noter.
- `.noter/trash` keeps prior note versions (at most one per note every ten minutes while editing), removed notes, and Finance snapshots. Settings → Recently deleted restores removed notes in both apps. Dated folders older than 30 days are deleted when a workspace opens; other files stay until you remove them.

Sync the **whole workspace folder, including `.noter`**. Syncthing performs the synchronization; Noter does not upload anything or require an account. If you have custom ignore rules, make sure they do not exclude `.noter` or its Finance template. App binaries, development caches, and the device's chosen-folder configuration are outside the workspace and should not be synced.

Add these temporary-file patterns to Syncthing's ignore list on each device (or each folder's existing root `.stignore` file). Keep `.noter` included. Ignore files themselves do not sync; patterns without a leading slash match filenames in subfolders too. See [Syncthing's ignore documentation](https://docs.syncthing.net/users/ignoring.html).

```text
.noter-*.tmp
.noter-write-*
```

Use a separate app installation identity on each device; sync the workspace, not the app configuration. Both clients use the [same versioned file contract](docs/FILE_STORAGE.md), checked by shared synthetic fixtures.

Noter checks for incoming changes every five seconds when there are no unsaved edits or open dialogs. You can also use File → Reload Synced Files. If another device changed other notes in the meantime, saving merges: your edited notes are written, theirs are kept, and the incoming changes load as soon as you pause, without resetting the note you are editing. Only when both devices edit the same note (or both restructure notes) does Noter stop and offer to keep both versions in a Recovered edits folder. Markdown conflict copies remain visible as separate notes. Finance changes from different devices merge automatically through the per-device logs; if two devices edit the same transaction before syncing, the later edit wins.

Desktop file storage, safe-path checks, revision hashing, recovery snapshots, and Excel ZIP compression/decompression run in Rust. Android uses Kotlin and the Storage Access Framework to access the same files. The JavaScript ZIP library is used only by tests. Excel import remains desktop-only; Android can export an Excel backup once a workbook has been imported on the desktop.

Desktop replacements use a temporary file and rename. Android's document providers do not offer atomic replacement: Noter verifies a temporary sibling, preserves the old document, and uses a device-private recovery journal to restore it if replacement is interrupted. Pending new content is retained for recovery. A workspace involves multiple files, so an interrupted sync or crash can still leave a partial set temporarily. Finance waits if its template and log fingerprints differ. An incomplete own-device log tail is backed up before the next complete batch is saved. After an uncertain Finance save, reload before editing again to preserve any already-completed batch.

Existing hidden files, symlinks, non-Markdown files, and `node_modules` are not imported as notes. A workspace supports up to 10,000 notes/folders, 10 MB per note, and 100 MB of Markdown content.

## Compatibility checks

`npm test` checks the shared file fixtures and native frontend persistence commands. `npm run desktop:test` saves and reopens the same Markdown/manifest fixture through Rust, and tests Finance tail recovery. To run Android's checks, build `:app:assembleDebugAndroidTest`, install both debug APKs on an emulator, then run `adb shell am instrument -w app.noter.test/app.noter.StorageContractCheck`. The native check covers the same manifest, Markdown and Finance fixtures, stale saves, replacement failures, recovery, foreground polling and note search. Search UI checks use synthetic notes and cover filters, opening results, clearing, Back, and preserving editor undo.

`npm test` also checks desktop editor and Finance interactions in an installed Chrome, Edge or Chromium browser using synthetic data and a temporary browser profile. Set `NOTER_TEST_BROWSER` to the browser executable path to choose one explicitly. If no browser is found, those checks report skips.

Existing notes JSON backups can still be restored in desktop Settings → Workspace. Existing Excel Finance backups can still be imported on desktop. The notes backup does not contain Finance.
