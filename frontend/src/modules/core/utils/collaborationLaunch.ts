const LAUNCH_ID_PATTERN = /^[A-Za-z0-9_-]{43}$/;

export function validateCollaborationLaunchUrl(value: string, configuredOrigin: string): URL {
  const expectedOrigin = new URL(configuredOrigin);
  const candidate = new URL(value);
  const fragment = new URLSearchParams(candidate.hash.replace(/^#/, ''));
  const fragmentEntries = [...fragment.entries()];
  const launchId = fragment.get('launchId') ?? '';

  if (
    expectedOrigin.protocol !== 'https:'
    || expectedOrigin.username !== ''
    || expectedOrigin.password !== ''
    || candidate.protocol !== 'https:'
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
