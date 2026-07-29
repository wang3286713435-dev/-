const LAUNCH_ID_PATTERN = /^[A-Za-z0-9_-]{43}$/;

function isExactLoopbackHost(hostname: string): boolean {
  return hostname === '127.0.0.1'
    || hostname === 'localhost'
    || hostname === '[::1]';
}

export function validateCollaborationLaunchUrl(
  value: string,
  configuredOrigin: string,
  allowLoopbackHttp = false
): URL {
  const expectedOrigin = new URL(configuredOrigin);
  const candidate = new URL(value);
  const fragment = new URLSearchParams(candidate.hash.replace(/^#/, ''));
  const fragmentEntries = [...fragment.entries()];
  const launchId = fragment.get('launchId') ?? '';
  const usesSecureTransport = expectedOrigin.protocol === 'https:'
    && candidate.protocol === 'https:';
  const usesAllowedLoopbackTransport = allowLoopbackHttp
    && expectedOrigin.protocol === 'http:'
    && candidate.protocol === 'http:'
    && isExactLoopbackHost(expectedOrigin.hostname)
    && candidate.hostname === expectedOrigin.hostname;

  if (
    (!usesSecureTransport && !usesAllowedLoopbackTransport)
    || expectedOrigin.username !== ''
    || expectedOrigin.password !== ''
    || candidate.username !== ''
    || candidate.password !== ''
    || candidate.origin !== expectedOrigin.origin
    || candidate.pathname !== '/launch'
    || candidate.search
    || fragmentEntries.length !== 1
    || fragmentEntries[0]?.[0] !== 'launchId'
    || !LAUNCH_ID_PATTERN.test(launchId)
  ) {
    throw new Error('协同平台跳转地址未通过安全校验');
  }

  return candidate;
}
