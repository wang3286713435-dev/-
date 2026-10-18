export type MemberSearchSurface = 'DIRECT' | 'MENTION';

export interface MemberSearchInput {
  projectId: number;
  viewGeneration: number;
  surface: MemberSearchSurface;
  query: string;
}

export interface MemberSearchRequest extends MemberSearchInput {
  signal: AbortSignal;
}

export interface DebouncedMemberSearch<TResult> {
  schedule: (input: MemberSearchInput) => void;
  cancel: () => void;
}

interface DebouncedMemberSearchOptions<TResult> {
  delayMs: number;
  execute: (request: MemberSearchRequest) => Promise<TResult>;
  accept: (request: MemberSearchRequest, result: TResult) => void;
  reject?: (request: MemberSearchRequest, error: unknown) => void;
  loading?: (input: MemberSearchInput, loading: boolean) => void;
}

export function createDebouncedMemberSearch<TResult>(
  options: DebouncedMemberSearchOptions<TResult>
): DebouncedMemberSearch<TResult> {
  let requestVersion = 0;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let activeController: AbortController | null = null;
  let activeInput: MemberSearchInput | null = null;

  function cancel(): void {
    requestVersion += 1;
    if (timer) clearTimeout(timer);
    timer = null;
    activeController?.abort();
    activeController = null;
    if (activeInput) options.loading?.(activeInput, false);
    activeInput = null;
  }

  function schedule(input: MemberSearchInput): void {
    cancel();
    const normalizedInput = {
      ...input,
      query: input.query.trim()
    };
    const version = requestVersion;
    activeInput = normalizedInput;
    options.loading?.(normalizedInput, true);
    timer = setTimeout(async () => {
      timer = null;
      if (version !== requestVersion) return;
      const controller = new AbortController();
      activeController = controller;
      const request = { ...normalizedInput, signal: controller.signal };
      try {
        const result = await options.execute(request);
        if (version === requestVersion && !controller.signal.aborted) {
          options.accept(request, result);
        }
      } catch (error) {
        if (version === requestVersion && !controller.signal.aborted) {
          options.reject?.(request, error);
        }
      } finally {
        if (version === requestVersion) {
          activeController = null;
          activeInput = null;
          options.loading?.(normalizedInput, false);
        }
      }
    }, options.delayMs);
  }

  return { schedule, cancel };
}
