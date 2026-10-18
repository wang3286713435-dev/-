export interface FileDeliveryPreparationLike {
  state: string;
  cacheHit: boolean;
  uploadedBytes: number;
  totalBytes: number;
  progressPercent: number;
  errorCode: string | null;
}

export interface FileDeliveryPreparationView {
  tone: 'info' | 'success' | 'danger';
  title: string;
  description: string;
  progressPercent: number;
  ready: boolean;
  retryable: boolean;
}

export function describeFileDeliveryPreparation(
  preparation: FileDeliveryPreparationLike
): FileDeliveryPreparationView {
  const progressPercent = Math.max(0, Math.min(100, preparation.progressPercent));

  if (preparation.state === 'READY') {
    return {
      tone: 'success',
      title: '高速缓存已就绪',
      description: preparation.cacheHit
        ? '文件已命中云端缓存，可以立即生成分享链接。'
        : '文件已安全传入云端缓存，可以生成分享链接。',
      progressPercent: 100,
      ready: true,
      retryable: false
    };
  }

  if (preparation.state === 'UPLOADING') {
    return {
      tone: 'info',
      title: '正在上传至高速缓存',
      description: '上传完成后会自动校验文件完整性。',
      progressPercent,
      ready: false,
      retryable: false
    };
  }

  if (preparation.state === 'VERIFYING') {
    return {
      tone: 'info',
      title: '正在校验文件完整性',
      description: '校验完成后即可生成安全分享链接。',
      progressPercent,
      ready: false,
      retryable: false
    };
  }

  if (preparation.state === 'QUOTA_WAITING') {
    return {
      tone: 'info',
      title: '正在整理高速缓存空间',
      description: '系统会自动释放长期未使用的缓存，请稍后查看。',
      progressPercent,
      ready: false,
      retryable: false
    };
  }

  if (preparation.state === 'FAILED' || preparation.state === 'CANCELLED') {
    return {
      tone: 'danger',
      title: '高速缓存准备失败',
      description: failureDescription(preparation.errorCode),
      progressPercent,
      ready: false,
      retryable: preparation.errorCode === 'CACHE_UPLOAD_FAILED'
        || preparation.errorCode === 'COS_TEMPORARILY_UNAVAILABLE'
        || preparation.errorCode === 'CACHE_QUOTA_WAITING'
    };
  }

  return {
    tone: 'info',
    title: '正在排队准备高速缓存',
    description: '可以关闭窗口，准备完成后再生成安全分享链接。',
    progressPercent,
    ready: false,
    retryable: false
  };
}

function failureDescription(errorCode: string | null): string {
  switch (errorCode) {
    case 'SOURCE_NOT_OBJECTIFIED':
      return '该文件尚未进入统一对象存储，暂时不能生成高速分享。';
    case 'SOURCE_VERSION_CHANGED':
      return '文件版本已更新，请重新准备当前版本。';
    case 'PROJECT_ACCESS_REVOKED':
    case 'FILE_ACTION_FORBIDDEN':
      return '当前项目权限已变化，请刷新后重试。';
    case 'SOURCE_RECYCLED':
      return '文件已进入回收站，不能继续分享。';
    case 'CACHE_CHECKSUM_MISMATCH':
      return '云端文件校验未通过，请联系管理员。';
    case 'COS_TEMPORARILY_UNAVAILABLE':
      return '高速下载服务暂时不可用，请稍后重试。';
    case 'CACHE_QUOTA_WAITING':
      return '高速缓存空间正在整理，请稍后重试。';
    default:
      return '云端传输暂时失败，请稍后重试。';
  }
}
