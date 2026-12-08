import { inject, type InjectionKey, type Ref } from 'vue';
import type { ViewerProgressEvent } from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';
import type { ProjectOverlayBootstrap } from '@/api/project-overlay-bootstrap';
import type { ProjectSingleViewerCapability } from '@/api/project-single-viewer-bootstrap';

export type AttestedProjectOverlayReceiver = Readonly<{
  origin: string;
  frameUrl: string;
  connect: (input: {
    targetWindow: Window;
    targetOrigin: string;
    payload: ProjectSingleViewerCapability | ProjectOverlayBootstrap;
    signal: AbortSignal;
    onProgress?: (progress: ViewerProgressEvent) => void;
  }) => Promise<void | { close: () => void }>;
}>;

// Composition may explicitly supply (or revoke) a pair. An absent provider
// uses only the caller's build-pinned release, never a URL-supplied receiver.
export const projectOverlayReceiverKey: InjectionKey<Readonly<Ref<AttestedProjectOverlayReceiver | null>> | null>
  = Symbol('project-overlay-attested-receiver');

export function useProjectOverlayReceiver(fallback: Readonly<Ref<AttestedProjectOverlayReceiver | null>> | null = null) {
  return inject(projectOverlayReceiverKey, fallback);
}

export function attestedViewerEndpoint(receiver: AttestedProjectOverlayReceiver | null | undefined) {
  if (!receiver || typeof window === 'undefined' || window.location.protocol !== 'https:'
    || typeof receiver.origin !== 'string' || typeof receiver.frameUrl !== 'string'
    || typeof receiver.connect !== 'function') return null;

  try {
    const url = new URL(receiver.frameUrl);
    if (url.protocol !== 'https:' || url.origin !== receiver.origin || url.origin === window.location.origin
      || receiver.frameUrl !== `${url.origin}${url.pathname}`
      || !/^\/(?:[A-Za-z0-9][A-Za-z0-9._-]*\/)*bim-viewer\.html$/.test(url.pathname)) return null;
    return { receiver, origin: url.origin, frameUrl: receiver.frameUrl, connect: receiver.connect };
  } catch {
    return null;
  }
}
