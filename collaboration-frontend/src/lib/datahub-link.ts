export const PRODUCTION_DATAHUB_ROOT = 'https://datahub.zhuoyusmart.top/';

export type DataHubEnvironment = 'development' | 'production';

export function resolveDataHubRoot(
  value: string | undefined,
  environment: DataHubEnvironment
): string | null {
  if (!value) return null;
  try {
    const url = new URL(value);
    const rootOnly = url.pathname === '/'
      && url.username === ''
      && url.password === ''
      && url.search === ''
      && url.hash === '';
    if (!rootOnly) return null;
    const productionOrigin = url.protocol === 'https:'
      && url.hostname === 'datahub.zhuoyusmart.top'
      && url.port === '';
    if (productionOrigin) return PRODUCTION_DATAHUB_ROOT;
    if (environment !== 'development') return null;
    const loopback = url.hostname === 'localhost'
      || url.hostname === '127.0.0.1'
      || url.hostname === '[::1]';
    return loopback
      && (url.protocol === 'http:' || url.protocol === 'https:')
      ? url.href
      : null;
  } catch {
    return null;
  }
}

export function requireProductionDataHubRoot(value: string | undefined): string {
  const resolved = resolveDataHubRoot(value, 'production');
  if (!resolved) {
    throw new Error(
      `VITE_DATAHUB_BASE_URL must resolve to ${PRODUCTION_DATAHUB_ROOT} for production builds`
    );
  }
  return resolved;
}

export function buildDataHubCatalogUrl(
  value: string | undefined,
  environment: DataHubEnvironment
): string | null {
  const root = resolveDataHubRoot(value, environment);
  return root ? new URL('/data-steward/catalog', root).href : null;
}
