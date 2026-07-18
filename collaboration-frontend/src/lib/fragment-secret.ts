export type FragmentSecretName = 'launchId' | 'activationId';

export type FragmentSecretLocation = {
  pathname: string;
  search: string;
  hash: string;
};

export type ConsumedFragmentSecret = {
  secret: string | null;
  clearedUrl: string;
};

export function consumeFragmentSecret(
  location: FragmentSecretLocation,
  secretName: FragmentSecretName
): ConsumedFragmentSecret {
  const clearedUrl = location.pathname || '/';
  if (location.search) {
    return { secret: null, clearedUrl };
  }
  const fragment = new URLSearchParams(location.hash.startsWith('#') ? location.hash.slice(1) : '');
  const keys = [...fragment.keys()];
  const values = fragment.getAll(secretName);
  const candidate = keys.length === 1 && keys[0] === secretName && values.length === 1
    ? values[0]?.trim() || ''
    : '';
  const secret = /^[A-Za-z0-9_-]{43}$/.test(candidate) ? candidate : null;
  return { secret, clearedUrl };
}

export function consumeLaunchFragment(location: FragmentSecretLocation): {
  launchId: string | null;
  clearedUrl: string;
} {
  const consumed = consumeFragmentSecret(location, 'launchId');
  return { launchId: consumed.secret, clearedUrl: consumed.clearedUrl };
}

export function consumeActivationFragment(location: FragmentSecretLocation): {
  activationId: string | null;
  clearedUrl: string;
} {
  const consumed = consumeFragmentSecret(location, 'activationId');
  return { activationId: consumed.secret, clearedUrl: consumed.clearedUrl };
}
