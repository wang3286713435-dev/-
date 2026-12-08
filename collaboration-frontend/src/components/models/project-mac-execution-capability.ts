import { z } from 'zod';

const capability = z.object({
  route: z.literal('MAC_OCI'),
  availability: z.unknown().optional(),
  maxConcurrent: z.unknown().optional()
});
const knownAvailability = z.enum(['AVAILABLE', 'BUSY', 'PAUSED', 'UNAVAILABLE']);
const positiveCount = z.number().int().safe().positive();

// Candidate fixture for the project-authorized executionCapability field only.
// The global dashboard workers array is not evidence about this project's route.
export function normalizeProjectMacExecutionCapability(raw: unknown) {
  const parsed = capability.safeParse(raw);
  if (!parsed.success) return null;
  const availability = knownAvailability.safeParse(parsed.data.availability);
  // An exact project route is independent from its runtime status. Do not
  // fall back to unrelated global workers when only health is unconfirmed.
  if (!availability.success) return { route: parsed.data.route, availability: 'UNKNOWN' as const, maxConcurrent: null };
  const count = positiveCount.safeParse(parsed.data.maxConcurrent);
  return { route: parsed.data.route, availability: availability.data, maxConcurrent: count.success ? count.data : null };
}

export type ProjectMacExecutionCapability = NonNullable<ReturnType<typeof normalizeProjectMacExecutionCapability>>;
