export type ViewerBootstrapUrls = {
  modelAccessAddress: string;
  engineStaticBase: string;
};

export function parsePositiveJobId(value: unknown): number | null {
  if (typeof value === 'number') {
    return Number.isSafeInteger(value) && value > 0 ? value : null;
  }
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) return null;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) ? parsed : null;
}

export function validateViewerBootstrapUrls(
  urls: ViewerBootstrapUrls,
  currentPageUrl: string
): ViewerBootstrapUrls {
  const page = new URL(currentPageUrl);
  const model = new URL(urls.modelAccessAddress, page);
  const engine = new URL(urls.engineStaticBase, page);
  const localDevelopment = page.protocol === 'http:' && ['127.0.0.1', 'localhost'].includes(page.hostname);

  for (const candidate of [model, engine]) {
    if (candidate.origin !== page.origin || (!localDevelopment && candidate.protocol !== 'https:')) {
      throw new Error('模型与引擎资源必须来自当前同一安全域名');
    }
  }

  return {
    modelAccessAddress: model.href,
    engineStaticBase: engine.href.replace(/\/$/, '')
  };
}
