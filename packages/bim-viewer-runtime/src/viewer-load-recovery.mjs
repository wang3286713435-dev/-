export function viewerLoadFailure(code, message, cause) {
  return Object.assign(new Error(message, cause === undefined ? undefined : {cause}), {code});
}

export function viewerHttpReadFailure(status) {
  return Object.assign(viewerLoadFailure('VIEWER_HTTP_READ_FAILED', '模型数据请求失败'), {status});
}

export async function fetchViewerArtifact(fetchArtifact, path, options) {
  try {
    const response = await fetchArtifact(path, options);
    if (options?.signal?.aborted) {
      try { void Promise.resolve(response?.body?.cancel?.()).catch(() => {}); } catch { /* The stream may be closed. */ }
      options.signal.throwIfAborted();
    }
    return response;
  } catch (error) {
    options?.signal?.throwIfAborted();
    if (error instanceof TypeError) throw viewerLoadFailure('VIEWER_NETWORK', '网络连接未完成', error);
    throw error;
  }
}

function errorStatus(error) {
  const wrapped = [error, error?.cause];
  for (const item of wrapped) {
    if (Number.isInteger(item?.status)) return item.status;
    const match = /^HTTP_(\d{3})$/.exec(item?.code ?? '')
      ?? /^几何包读取失败（HTTP (\d{3})）/.exec(item?.message ?? '');
    if (match) return Number(match[1]);
  }
  const treeCodes = error?.treeSourceErrors;
  return Array.isArray(treeCodes) && treeCodes.length
    ? errorStatus({code: treeCodes.find(code => /^HTTP_\d{3}$/.test(code))})
    : undefined;
}

/** Return display text and an explicit next action without exposing server messages or URLs. */
export function describeViewerLoadError(error, {scope = 'model', graphicsLost = false, graphicsUnsupported = false} = {}) {
  const title = scope === 'system' ? '系统数据暂不可用' : scope === 'member' ? '专业暂未载入' : '模型暂时无法打开';
  const result = (kind, message, action) => Object.freeze({kind, title, message, action});
  const code = error?.reasonCode ?? error?.code;
  if (graphicsUnsupported || code === 'VIEWER_GRAPHICS_UNSUPPORTED')
    return result('graphics', '此浏览器无法启动三维图形。请用支持 WebGL 2 的浏览器打开原链接。', null);
  if (graphicsLost || code === 'VIEWER_GRAPHICS_CONTEXT_LOST')
    return result('graphics', '图形连接未能恢复。可重新打开当前分享。', 'reload');
  if (error instanceof AggregateError && error.errors.length) {
    const failures = error.errors.map(item => describeViewerLoadError(item, {scope}));
    if (failures.every(item => item.kind === failures[0].kind)) return failures[0];
  }
  const status = errorStatus(error);
  if (status === 410 || code === 'SHARE_EXPIRED')
    return result('expired', '分享已过期，请联系分享人获取有效链接。', null);
  if (status === 401 || status === 403 || code === 'SAMPLE_MODEL_PERMISSION_DENIED' || code === 'VIEWER_PERMISSION_DENIED')
    return result('permission', '当前账号或链接无权读取这份数据，请核对访问权限。', null);
  if (scope === 'model' && code === 'GEOMETRY_BODY_IDLE_TIMEOUT')
    return result('timeout', '几何包下载停滞，模型尚未显示。可重新加载。', 'retry');
  if (scope === 'model' && code === 'GEOMETRY_RESPONSE_TIMEOUT')
    return result('timeout', '几何包请求未及时收到响应，可重新加载。', 'retry');
  if (status === 408 || error?.name === 'TimeoutError' || typeof code === 'string' && code.endsWith('_TIMEOUT')
    || error?.message === 'INSPECTION_READ_TIMEOUT')
    return result('timeout', '读取超时，请重试。', 'retry');
  if (status === 429 || status >= 500 || code === 'VIEWER_NETWORK')
    return result('network', '连接暂时不可用，请检查网络后重试。', 'retry');
  if (status === 404)
    return result('missing', '模型数据暂未就绪，请稍后重试。', 'retry');
  if (code === 'VIEWER_INVALID_DATA' || code === 'GEOMETRY_CHECKSUM_MISMATCH' || code === 'GEOMETRY_CHECKSUM_INVALID')
    return result('integrity', '数据与当前模型版本不匹配，请联系项目方核对。', null);
  return result('unavailable', '暂时无法完成读取，请重试。', 'retry');
}
