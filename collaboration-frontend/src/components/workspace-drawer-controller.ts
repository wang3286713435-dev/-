export type DrawerCloseReason =
  | 'button'
  | 'escape'
  | 'route'
  | 'breakpoint'
  | 'unmount';

export type WorkspaceDrawerAdapter = {
  setBackgroundInert(inert: boolean): void;
  setScrollLocked(locked: boolean): void;
  focusInitial(): void;
  restoreTriggerFocus(): void;
  trapFocus(backwards: boolean): boolean;
};

export function createWorkspaceDrawerController(adapter: WorkspaceDrawerAdapter) {
  let open = false;

  function openDrawer(): void {
    if (open) return;
    open = true;
    adapter.setBackgroundInert(true);
    adapter.setScrollLocked(true);
    adapter.focusInitial();
  }

  function closeDrawer(reason: DrawerCloseReason): void {
    if (!open) return;
    open = false;
    adapter.setBackgroundInert(false);
    adapter.setScrollLocked(false);
    if (reason !== 'unmount') adapter.restoreTriggerFocus();
  }

  function handleKeydown(event: Pick<KeyboardEvent, 'key' | 'shiftKey' | 'preventDefault'>): void {
    if (!open) return;
    if (event.key === 'Escape') {
      event.preventDefault();
      closeDrawer('escape');
      return;
    }
    if (event.key === 'Tab' && adapter.trapFocus(event.shiftKey)) {
      event.preventDefault();
    }
  }

  return {
    get isOpen() {
      return open;
    },
    open: openDrawer,
    close: closeDrawer,
    handleKeydown,
    routeChanged: () => closeDrawer('route'),
    wideBreakpointEntered: () => closeDrawer('breakpoint'),
    dispose: () => closeDrawer('unmount')
  };
}
