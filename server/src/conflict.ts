import type {
  AuthenticatedDevice,
  Env,
  ProgressChangeInput,
  ProgressChangeResult,
  StoredProgressRow,
} from "./types";

function mapRowToRecord(row: StoredProgressRow): ProgressChangeResult["record"] {
  return {
    read: row.read === 1,
    bookmark: row.bookmark === 1,
    pageNumber: row.page_number,
    offsetFraction: row.offset_fraction,
    revision: row.revision,
    seq: row.seq,
    editedAt: row.edited_at,
    updatedBy: row.updated_by,
  };
}

function clampFraction(value: number): number {
  if (!Number.isFinite(value)) return 0;
  return Math.max(0, Math.min(1, value));
}

/**
 * Adjusts a queued device-local `editedAt` timestamp into approximate server time
 * using the current clock offset (`serverNow - clientNow`).
 * Untouched pre-sync records (`editedAt <= 0`) keep `0` so real timestamped edits win.
 */
export function adjustClientTimestamp(
  editedAt: number,
  clientNow: number,
  serverNow: number,
): number {
  if (!Number.isFinite(editedAt) || editedAt <= 0) {
    return 0;
  }
  const safeClientNow = Number.isFinite(clientNow) && clientNow > 0 ? clientNow : serverNow;
  const skew = serverNow - safeClientNow;
  return Math.max(0, Math.min(serverNow, Math.round(editedAt + skew)));
}

/**
 * Returns true if an incoming progress record represents untouched/empty progress
 * (`!read && !bookmark && pageNumber <= 0 && offsetFraction <= 0`).
 */
export function isEmptyProgress(change: ProgressChangeInput): boolean {
  return (
    !change.read &&
    !change.bookmark &&
    change.pageNumber <= 0 &&
    clampFraction(change.offsetFraction) <= 0
  );
}

export async function allocateSeqBlock(env: Env, count: number): Promise<number> {
  if (count <= 0) return 0;
  const row = await env.DB.prepare(
    "UPDATE sync_meta SET last_seq = last_seq + ? WHERE id = 1 RETURNING last_seq",
  )
    .bind(count)
    .first<{ last_seq: number }>();

  if (!row) {
    throw new Error("sync_meta row is missing; run schema.sql first");
  }
  return row.last_seq - count + 1;
}

export async function allocateNextSeq(env: Env): Promise<number> {
  return allocateSeqBlock(env, 1);
}

export function buildProgressUpsertStatement(
  env: Env,
  device: AuthenticatedDevice,
  change: ProgressChangeInput,
  nextSeq: number,
  clientNow: number,
  serverNow: number,
): D1PreparedStatement {
  const readInt = change.read ? 1 : 0;
  const bookmarkInt = change.bookmark ? 1 : 0;
  const pageNumber = Math.max(0, Math.trunc(change.pageNumber));
  const offsetFraction = clampFraction(change.offsetFraction);
  const baseRevision = Math.max(0, Math.trunc(change.baseRevision));
  const adjustedEditedAt = adjustClientTimestamp(change.editedAt, clientNow, serverNow);

  return env.DB.prepare(
    `INSERT INTO chapter_progress (
       source_id, manga_url, chapter_url,
       read, bookmark, page_number, offset_fraction,
       revision, seq, edited_at, updated_by
     )
     VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)
     ON CONFLICT(source_id, manga_url, chapter_url) DO UPDATE SET
       read = excluded.read,
       bookmark = excluded.bookmark,
       page_number = excluded.page_number,
       offset_fraction = excluded.offset_fraction,
       revision = chapter_progress.revision + 1,
       seq = excluded.seq,
       edited_at = excluded.edited_at,
       updated_by = excluded.updated_by
     WHERE chapter_progress.revision = ?
     RETURNING source_id, manga_url, chapter_url, read, bookmark, page_number, offset_fraction,
               revision, seq, edited_at, updated_by`,
  ).bind(
    change.sourceId,
    change.mangaUrl,
    change.chapterUrl,
    readInt,
    bookmarkInt,
    pageNumber,
    offsetFraction,
    nextSeq,
    adjustedEditedAt,
    device.deviceId,
    baseRevision,
  );
}

export function mapProgressRowToResult(
  change: ProgressChangeInput,
  status: ProgressChangeResult["status"],
  row: StoredProgressRow,
): ProgressChangeResult {
  return {
    sourceId: change.sourceId,
    mangaUrl: change.mangaUrl,
    chapterUrl: change.chapterUrl,
    status,
    record: mapRowToRecord(row),
  };
}

export async function resolveEmptyFirstSyncProgress(
  env: Env,
  device: AuthenticatedDevice,
  change: ProgressChangeInput,
): Promise<ProgressChangeResult> {
  const existing = await env.DB.prepare(
    `SELECT source_id, manga_url, chapter_url, read, bookmark, page_number, offset_fraction,
            revision, seq, edited_at, updated_by
     FROM chapter_progress
     WHERE source_id = ? AND manga_url = ? AND chapter_url = ?`,
  )
    .bind(change.sourceId, change.mangaUrl, change.chapterUrl)
    .first<StoredProgressRow>();

  return {
    sourceId: change.sourceId,
    mangaUrl: change.mangaUrl,
    chapterUrl: change.chapterUrl,
    status: "ignored_empty",
    record: existing
      ? mapRowToRecord(existing)
      : {
          read: false,
          bookmark: false,
          pageNumber: 0,
          offsetFraction: 0,
          revision: 0,
          seq: 0,
          editedAt: 0,
          updatedBy: device.deviceId,
        },
  };
}

/**
 * Applies a single chapter progress change inside D1 using a conditional SQL upsert:
 * 1. If first-sync and empty, never overwrite existing server progress.
 * 2. Conditional INSERT / ON CONFLICT DO UPDATE ... WHERE chapter_progress.revision = baseRevision.
 * 3. On revision mismatch, resolve by server-corrected edit time, update atomically, and log the loser.
 */
export async function applyProgressChange(
  env: Env,
  device: AuthenticatedDevice,
  change: ProgressChangeInput,
  clientNow: number,
  serverNow: number,
): Promise<ProgressChangeResult> {
  if (change.isFirstSync && isEmptyProgress(change)) {
    return resolveEmptyFirstSyncProgress(env, device, change);
  }

  const nextSeq = await allocateNextSeq(env);

  // Conditional upsert inside SQL itself: matches new inserts or matching baseRevision atomically.
  const upsertResult = await buildProgressUpsertStatement(
    env,
    device,
    change,
    nextSeq,
    clientNow,
    serverNow,
  ).run<StoredProgressRow>();

  const acceptedRow = upsertResult.results?.[0];
  if (acceptedRow) {
    return mapProgressRowToResult(change, "accepted", acceptedRow);
  }

  return resolveProgressConflict(env, device, change, nextSeq, clientNow, serverNow);
}

export async function resolveProgressConflict(
  env: Env,
  device: AuthenticatedDevice,
  change: ProgressChangeInput,
  nextSeq: number,
  clientNow: number,
  serverNow: number,
): Promise<ProgressChangeResult> {
  const readInt = change.read ? 1 : 0;
  const bookmarkInt = change.bookmark ? 1 : 0;
  const pageNumber = Math.max(0, Math.trunc(change.pageNumber));
  const offsetFraction = clampFraction(change.offsetFraction);
  const adjustedEditedAt = adjustClientTimestamp(change.editedAt, clientNow, serverNow);

  // Real revision conflict: read current row and resolve using server-corrected timestamps.
  const existing = await env.DB.prepare(
    `SELECT source_id, manga_url, chapter_url, read, bookmark, page_number, offset_fraction,
            revision, seq, edited_at, updated_by
     FROM chapter_progress
     WHERE source_id = ? AND manga_url = ? AND chapter_url = ?`,
  )
    .bind(change.sourceId, change.mangaUrl, change.chapterUrl)
    .first<StoredProgressRow>();

  if (!existing) {
    throw new Error("Conditional upsert returned 0 rows, but conflicting row was not found");
  }

  const clientWins =
    adjustedEditedAt > existing.edited_at ||
    (adjustedEditedAt === existing.edited_at &&
      adjustedEditedAt > 0 &&
      device.deviceId > existing.updated_by);

  if (clientWins) {
    const [updateRes] = await env.DB.batch<StoredProgressRow>([
      env.DB.prepare(
        `UPDATE chapter_progress
         SET read = ?,
             bookmark = ?,
             page_number = ?,
             offset_fraction = ?,
             revision = revision + 1,
             seq = ?,
             edited_at = ?,
             updated_by = ?
         WHERE source_id = ? AND manga_url = ? AND chapter_url = ? AND revision = ?
         RETURNING source_id, manga_url, chapter_url, read, bookmark, page_number, offset_fraction,
                   revision, seq, edited_at, updated_by`,
      ).bind(
        readInt,
        bookmarkInt,
        pageNumber,
        offsetFraction,
        nextSeq,
        adjustedEditedAt,
        device.deviceId,
        change.sourceId,
        change.mangaUrl,
        change.chapterUrl,
        existing.revision,
      ),
      env.DB.prepare(
        `INSERT INTO conflict_log (
           source_id, manga_url, chapter_url,
           winner_device_id, loser_device_id, winner_revision,
           loser_read, loser_bookmark, loser_page_number, loser_offset_fraction,
           loser_edited_at, resolved_at
         )
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).bind(
        change.sourceId,
        change.mangaUrl,
        change.chapterUrl,
        device.deviceId,
        existing.updated_by,
        existing.revision + 1,
        existing.read,
        existing.bookmark,
        existing.page_number,
        existing.offset_fraction,
        existing.edited_at,
        serverNow,
      ),
    ]);

    const updated = updateRes.results?.[0];
    if (updated) {
      return {
        sourceId: change.sourceId,
        mangaUrl: change.mangaUrl,
        chapterUrl: change.chapterUrl,
        status: "conflict_client_won",
        record: mapRowToRecord(updated),
      };
    }
  }

  // Server wins (or concurrent writer raced ahead): log incoming loser and return server state.
  await env.DB.prepare(
    `INSERT INTO conflict_log (
       source_id, manga_url, chapter_url,
       winner_device_id, loser_device_id, winner_revision,
       loser_read, loser_bookmark, loser_page_number, loser_offset_fraction,
       loser_edited_at, resolved_at
     )
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  )
    .bind(
      change.sourceId,
      change.mangaUrl,
      change.chapterUrl,
      existing.updated_by,
      device.deviceId,
      existing.revision,
      readInt,
      bookmarkInt,
      pageNumber,
      offsetFraction,
      adjustedEditedAt,
      serverNow,
    )
    .run();

  return {
    sourceId: change.sourceId,
    mangaUrl: change.mangaUrl,
    chapterUrl: change.chapterUrl,
    status: "conflict_server_won",
    record: mapRowToRecord(existing),
  };
}
