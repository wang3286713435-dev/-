export interface ControlledDownloadFrame {
  src: string;
  hidden: boolean;
  referrerPolicy: string;
  setAttribute(name: string, value: string): void;
  remove(): void;
}

export interface DownloadLaunchEnvironment {
  createFrame(): ControlledDownloadFrame;
  appendFrame(frame: ControlledDownloadFrame): void;
}

function browserDownloadEnvironment(): DownloadLaunchEnvironment {
  return {
    createFrame: () => document.createElement('iframe'),
    appendFrame: frame => document.body.append(frame as HTMLIFrameElement)
  };
}

export function launchControlledDownload(
  accessUrl: string,
  environment: DownloadLaunchEnvironment = browserDownloadEnvironment()
) {
  if (!accessUrl.trim()) {
    throw new Error('下载地址不可用');
  }
  const frame = environment.createFrame();
  frame.hidden = true;
  frame.referrerPolicy = 'no-referrer';
  frame.setAttribute('aria-hidden', 'true');
  frame.src = accessUrl;
  environment.appendFrame(frame);

  // Keep the browsing context alive for arbitrarily large downloads. The page
  // lifecycle will reclaim it; callers may remove it explicitly if needed.
  return () => frame.remove();
}
