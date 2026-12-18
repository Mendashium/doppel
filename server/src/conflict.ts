import type {
  AuthenticatedDevice,
  Env,
  ProgressChangeInput,
  ProgressChangeResult,
} from "./types";

/**
 * Adjusts a queued device-local `editedAt` timestamp into approximate server time
 * using the current clock offset (`serverNow - clientNow`).
 */
export function adjustClientTimestamp(
  editedAt: number,
  clientNow: number,
  serverNow: number,
): number {
  // Guided exercise: implement clock-skew correction (keeping editedAt = 0 as 0 for untouched pre-sync rows).
  throw new Error("TODO: implement adjustClientTimestamp in server/src/conflict.ts");
}

/**
 * Returns true if an incoming progress record represents untouched/empty progress
 * (`!read && !bookmark && pageNumber == 0 && offsetFraction <= 0`).
 */
export function isEmptyProgress(change: ProgressChangeInput): boolean {
  // Guided exercise: implement empty-progress check for first-sync safety.
  throw new Error("TODO: implement isEmptyProgress in server/src/conflict.ts");
}

/**
 * Applies a single chapter progress change inside D1 using a conditional SQL upsert:
 * 1. If first-sync and empty, do not overwrite existing progress.
 * 2. Conditional INSERT / ON CONFLICT DO UPDATE ... WHERE chapter_progress.revision = baseRevision.
 * 3. On revision mismatch, resolve by server-corrected timestamp, update conditionally, and write conflict_log.
 */
export async function applyProgressChange(
  env: Env,
  device: AuthenticatedDevice,
  change: ProgressChangeInput,
  clientNow: number,
  serverNow: number,
): Promise<ProgressChangeResult> {
  // Guided exercise: implement conditional SQL upsert and conflict resolution rules.
  throw new Error("TODO: implement applyProgressChange in server/src/conflict.ts");
}
