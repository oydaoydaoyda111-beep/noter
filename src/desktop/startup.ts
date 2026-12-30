import { desktop, selectedFolder, chooseFolder, missingFiles, acceptMissingFiles } from './platform';
import { el, button, problemText } from '../ui/dom';
export async function prepareWorkspace(mount: HTMLElement) {
  if (!desktop) {
    const shell = el('main', 'desktop-setup'), card = el('section', 'desktop-setup-card');
    card.append(el('h1', '', 'Open Noter on desktop or Android.'), el('p', '', 'Your workspace lives in local files that you can sync with Syncthing. The browser app has been retired.'));
    shell.append(card); mount.replaceChildren(shell);
    return false;
  }
  if (await selectedFolder()) return true;
  showWorkspaceSetup(mount); return false;
}
/** Lists missing workspace files with a way to open without them; null when files are not the problem. */
export async function missingFilesNotice(open: () => void): Promise<HTMLElement | null> {
  const paths = await missingFiles();
  if (!paths.length) return null;
  const notice = el('div', 'missing-files'); notice.dataset.missing = paths.join('\n');
  const list = el('ul');
  for (const path of paths.slice(0, 8)) list.append(el('li', '', path));
  if (paths.length > 8) list.append(el('li', '', `and ${(paths.length - 8).toLocaleString()} more`));
  const accept = button('Open anyway', 'button-secondary'); accept.textContent = 'Open anyway';
  const status = el('p'); status.setAttribute('role', 'alert');
  accept.onclick = async () => {
    accept.disabled = true;
    try { await acceptMissingFiles(paths); open(); } catch (error) { status.textContent = problemText(error); } finally { accept.disabled = false; }
  };
  notice.append(el('p', '', `${paths.length === 1 ? 'A file is' : `${paths.length.toLocaleString()} files are`} missing from this workspace. If Syncthing is still running, wait for it to finish.`), list,
    el('p', '', 'Open anyway removes them from the list on all synced devices. A file that arrives later appears as a note again.'), accept, status);
  return notice;
}
export function showWorkspaceSetup(mount: HTMLElement, problem?: unknown) {
  mount.replaceChildren();
  const shell = el('main', 'desktop-setup'), card = el('section', 'desktop-setup-card');
  if (problem) card.append(el('h1', '', 'Your notes could not be opened.'), el('p', '', 'Noter could not read the workspace folder. The reason is below. Once it is solved, try again.'));
  else card.append(el('h1', '', 'Choose a home for your notes.'), el('p', '', 'Open an existing Markdown folder or choose an empty folder. Noter saves notes as .md files, ready to sync with Syncthing.'), el('p', 'setting-description', 'Sync the whole folder, including .noter, to keep settings, databases, and Finance together.'));
  const chooseLabel = problem ? 'Choose another folder' : 'Choose workspace folder';
  const choose = button(chooseLabel, problem ? 'button-secondary' : 'button-primary'); choose.textContent = chooseLabel;
  const status = el('p', 'finance-error'); status.setAttribute('role', 'alert'); if (problem) status.textContent = problemText(problem);
  choose.onclick = async () => { choose.disabled = true; try { if (await chooseFolder()) location.reload(); } catch (error) { status.textContent = problemText(error); } finally { choose.disabled = false; } };
  const retry = button('Try again', 'button-primary'); retry.textContent = 'Try again'; retry.onclick = () => location.reload();
  if (problem) card.append(retry); card.append(choose, status); shell.append(card); mount.append(shell);
  if (problem) void missingFilesNotice(() => location.reload()).then(notice => { if (notice) { status.textContent = ''; card.append(notice); } });
}
