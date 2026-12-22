import { isLocalIntranetOrigin } from '@/api/office-upload';

export const INTRANET_ONLY_NOTICE =
  '当前平台已切换为仅内网访问模式，请使用公司局域网 192.168 地址访问。';

export function isBlockedByIntranetOnlyMode(
  origin: string | undefined,
  intranetOnlyFlag: boolean,
  pathname?: string
): boolean {
  if (!intranetOnlyFlag) return false;
  if (pathname === '/public/model-preview' || pathname === '/public-bim-viewer.html') {
    return false;
  }
  return !isLocalIntranetOrigin(origin);
}
