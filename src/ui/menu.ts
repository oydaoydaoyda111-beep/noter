import { el, button } from './dom';
import { icon, type IconName } from './icons';

/** `hint` shows a keyboard shortcut; `separator` draws a divider above the item. */
export interface MenuItem { label: string; icon: IconName; action: () => void; danger?: boolean; hint?: string; separator?: boolean; disabled?: boolean; }

let dismissCurrent: (() => void) | null = null;

export function showMenu(x: number, y: number, items: MenuItem[], trigger?: HTMLElement, label = 'File actions') {
  dismissCurrent?.();
  const menu = el('div', 'context-menu');
  menu.id = `context-menu-${crypto.randomUUID()}`;
  menu.setAttribute('role', 'menu');
  menu.setAttribute('aria-label', label);
  let open = true;
  const close = (restoreFocus = false) => {
    if (!open) return;
    open = false;
    menu.remove();
    if (trigger?.getAttribute('aria-controls') === menu.id) { trigger.setAttribute('aria-expanded', 'false'); trigger.removeAttribute('aria-controls'); }
    document.removeEventListener('pointerdown', outside);
    document.removeEventListener('keydown', escape);
    document.removeEventListener('scroll', scroll, true);
    window.removeEventListener('resize', resize);
    if (dismissCurrent === close) dismissCurrent = null;
    if (restoreFocus) trigger?.focus();
  };
  trigger?.setAttribute('aria-haspopup', 'menu'); trigger?.setAttribute('aria-expanded', 'true'); trigger?.setAttribute('aria-controls', menu.id);
  const outside = (event: PointerEvent) => { if (!menu.contains(event.target as Node)) close(); };
  const escape = (event: KeyboardEvent) => { if (event.key === 'Escape') { event.preventDefault(); close(true); } };
  const scroll = (event: Event) => { if (!(event.target instanceof Node) || !menu.contains(event.target)) close(); };
  const resize = () => close(true);
  for (const item of items) {
    const control = button(item.label, `menu-item${item.danger ? ' danger' : ''}`);
    control.setAttribute('role', 'menuitem'); control.append(icon(item.icon), el('span', 'menu-label', item.label));
    if (item.hint) control.append(el('kbd', 'menu-hint', item.hint));
    control.disabled = !!item.disabled;
    control.onclick = () => { close(true); item.action(); };
    if (item.separator && menu.childElementCount) { const separator = el('div', 'menu-separator'); separator.setAttribute('role', 'separator'); menu.append(separator); }
    menu.append(control);
  }
  document.body.append(menu);
  const bounds = menu.getBoundingClientRect();
  menu.style.left = `${Math.max(8, Math.min(x, innerWidth - bounds.width - 8))}px`;
  menu.style.top = `${Math.max(8, Math.min(y, innerHeight - bounds.height - 8))}px`;
  menu.addEventListener('keydown', event => {
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
    const controls = Array.from(menu.querySelectorAll<HTMLButtonElement>('button:not(:disabled)'));
    if (!controls.length) return;
    const index = controls.indexOf(document.activeElement as HTMLButtonElement);
    event.preventDefault();
    const next = event.key === 'Home' ? 0 : event.key === 'End' ? controls.length - 1 : (index + (event.key === 'ArrowDown' ? 1 : -1) + controls.length) % controls.length;
    controls[next]?.focus();
  });
  menu.addEventListener('focusout', event => { if (!(event.relatedTarget instanceof Node) || !menu.contains(event.relatedTarget)) close(); });
  menu.querySelector<HTMLButtonElement>('button:not(:disabled)')?.focus();
  document.addEventListener('pointerdown', outside);
  document.addEventListener('keydown', escape);
  document.addEventListener('scroll', scroll, true);
  window.addEventListener('resize', resize);
  dismissCurrent = close;
}
