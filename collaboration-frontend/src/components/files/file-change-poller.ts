import type { UnifiedFileProjectChanges } from '@zhuoyu/platform-contracts';

type PollerOptions = {
  readChanges: (afterCursor: string | null) => Promise<UnifiedFileProjectChanges>;
  refresh: () => Promise<void>;
  onError: (error: unknown) => void;
  intervalMs?: number;
  setTimer?: (callback: () => void, delay: number) => number;
  clearTimer?: (timer: number) => void;
};

export class UnifiedFileChangePoller {
  cursor: string | null = null;

  private active = false;
  private visible = true;
  private generation = 0;
  private timer: number | null = null;
  private readonly intervalMs: number;
  private readonly setTimer: NonNullable<PollerOptions['setTimer']>;
  private readonly clearTimer: NonNullable<PollerOptions['clearTimer']>;

  constructor(private readonly options: PollerOptions) {
    this.intervalMs = options.intervalMs ?? 10_000;
    this.setTimer = options.setTimer ?? ((callback, delay) => window.setTimeout(callback, delay));
    this.clearTimer = options.clearTimer ?? ((timer) => window.clearTimeout(timer));
  }

  start(): void {
    this.stopTimer();
    this.active = true;
    const generation = ++this.generation;
    if (this.visible) void this.poll(generation);
  }

  stop(): void {
    this.active = false;
    ++this.generation;
    this.stopTimer();
    this.cursor = null;
  }

  setVisible(visible: boolean): void {
    if (visible === this.visible) return;
    this.visible = visible;
    ++this.generation;
    this.stopTimer();
    if (visible && this.active) {
      void this.poll(this.generation);
    }
  }

  private async poll(generation: number): Promise<void> {
    if (!this.isCurrent(generation)) return;
    try {
      const page = await this.options.readChanges(this.cursor);
      if (!this.isCurrent(generation)) return;
      this.cursor = page.nextCursor;
      if (page.requiresFullRefresh || page.items.length > 0) {
        await this.options.refresh();
      }
      if (!this.isCurrent(generation)) return;
      this.schedule(generation, page.hasMore ? 0 : this.intervalMs);
    } catch (error) {
      if (!this.isCurrent(generation)) return;
      this.options.onError(error);
      this.schedule(generation, this.intervalMs);
    }
  }

  private schedule(generation: number, delay: number): void {
    this.stopTimer();
    this.timer = this.setTimer(() => {
      this.timer = null;
      void this.poll(generation);
    }, delay);
  }

  private stopTimer(): void {
    if (this.timer === null) return;
    this.clearTimer(this.timer);
    this.timer = null;
  }

  private isCurrent(generation: number): boolean {
    return this.active && this.visible && generation === this.generation;
  }
}
