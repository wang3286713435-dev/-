import { PRECISION_CANDIDATE_LIMITS } from './viewer-precision-admission.mjs';

const MiB = 1024 * 1024;
const mobileLimits = { geometricComponentCount: 20_000, fragmentBytes: 16 * MiB, triangleCount: 5_000_000 };
const desktopLimits = { geometricComponentCount: 80_000, fragmentBytes: 64 * MiB, triangleCount: 50_000_000 };
const positiveInteger = value => Number.isSafeInteger(value) && value > 0;

/** The live geometry layers query the loaded sources in full. A display-only
 * filter does not lower this cost. The limits are bounds, not hardware guarantees. */
export function evaluateExplosionBudget({ geometryCount, fragmentBytes, triangleCount, mobile, memoryGiB, cores } = {}) {
  if (!positiveInteger(geometryCount) || !positiveInteger(fragmentBytes)) return { allowed: false, reason: 'SIZE_UNKNOWN' };
  const limited = (memoryGiB > 0 && memoryGiB < 4) || (cores > 0 && cores < 4) || (mobile && !(memoryGiB >= 4));
  const limits = limited ? PRECISION_CANDIDATE_LIMITS : mobile ? mobileLimits : desktopLimits;
  if (geometryCount > limits.geometricComponentCount || fragmentBytes > limits.fragmentBytes
    || (positiveInteger(triangleCount) && triangleCount > limits.triangleCount)) return { allowed: false, reason: 'LIMIT' };
  if ((mobile || limited) && !positiveInteger(triangleCount)
    && (geometryCount > 3_000 || fragmentBytes > 2 * MiB)) return { allowed: false, reason: 'SIZE_UNKNOWN' };
  return { allowed: true, reason: null };
}
