import { adjustClientTimestamp, allocateNextSeq } from "./conflict";
import type {
  AuthenticatedDevice,
  CategoryChangeInput,
  CategoryChangeResult,
  CategoryRecordDto,
  Env,
  LibraryChangeInput,
  LibraryChangeResult,
  LibraryRecordDto,
  StoredCategoryRow,
  StoredLibraryRow,
} from "./types";

function parseCategoryIds(jsonStr: string): string[] {
  try {
    const parsed = JSON.parse(jsonStr);
    if (Array.isArray(parsed)) {
      return parsed.filter((item): item is string => typeof item === "string" && item.length > 0);
    }
  } catch {
    // Fall back safely on malformed JSON.
  }
  return [];
}

function normalizeCategoryIds(ids: string[] | undefined): string[] {
  if (!Array.isArray(ids)) return [];
  return Array.from(new Set(ids.filter((id) => typeof id === "string" && id.trim().length > 0)));
}

export function mapLibraryRowToRecord(row: StoredLibraryRow): LibraryRecordDto {
  return {
    inLibrary: row.in_library === 1,
    dateAdded: row.date_added,
    title: row.title,
    author: row.author,
    artist: row.artist,
    description: row.description,
    genres: row.genres,
    status: row.status,
    thumbnailUrl: row.thumbnail_url,
    categoryIds: parseCategoryIds(row.category_ids_json),
    revision: row.revision,
    seq: row.seq,
    editedAt: row.edited_at,
    updatedBy: row.updated_by,
  };
}

export function mapCategoryRowToRecord(row: StoredCategoryRow): CategoryRecordDto {
  return {
    name: row.name,
    sortOrder: row.sort_order,
    flags: row.flags,
    deleted: row.deleted === 1,
    revision: row.revision,
    seq: row.seq,
    editedAt: row.edited_at,
    updatedBy: row.updated_by,
  };
}

/**
 * Applies a single library addition/removal/category-assignment update using conditional SQL upsert:
 * 1. First-sync non-library rows (not favorited) never overwrite existing library state (`ignored_empty`).
 * 2. Conditional INSERT / ON CONFLICT DO UPDATE ... WHERE revision = baseRevision checks concurrency in SQL.
 * 3. On mismatch, resolves by server-corrected timestamp and writes the losing snapshot to `library_conflict_log`.
 */
export async function resolveEmptyFirstSyncLibrary(
  env: Env,
  device: AuthenticatedDevice,
  change: LibraryChangeInput,
): Promise<LibraryChangeResult> {
  const existing = await env.DB.prepare(
    `SELECT * FROM library_entries WHERE source_id = ? AND manga_url = ?`,
  )
    .bind(change.sourceId, change.mangaUrl)
    .first<StoredLibraryRow>();

  return {
    sourceId: change.sourceId,
    mangaUrl: change.mangaUrl,
    status: "ignored_empty",
    record: existing
      ? mapLibraryRowToRecord(existing)
      : {
          inLibrary: false,
          dateAdded: 0,
          title: change.title,
          author: change.author ?? null,
          artist: change.artist ?? null,
          description: change.description ?? null,
          genres: change.genres ?? null,
          status: change.status,
          thumbnailUrl: change.thumbnailUrl ?? null,
          categoryIds: [],
          revision: 0,
          seq: 0,
          editedAt: 0,
          updatedBy: device.deviceId,
        },
  };
}

export function buildLibraryUpsertStatement(
  env: Env,
  device: AuthenticatedDevice,
  change: LibraryChangeInput,
  nextSeq: number,
  clientNow: number,
  serverNow: number,
): D1PreparedStatement {
  const inLibraryInt = change.inLibrary ? 1 : 0;
  const dateAdded = Math.max(0, Math.trunc(change.dateAdded));
  const normalizedCategoryIds = change.inLibrary ? normalizeCategoryIds(change.categoryIds) : [];
  const categoryIdsJson = JSON.stringify(normalizedCategoryIds);
  const baseRevision = Math.max(0, Math.trunc(change.baseRevision));
  const adjustedEditedAt = adjustClientTimestamp(change.editedAt, clientNow, serverNow);

  return env.DB.prepare(
    `INSERT INTO library_entries (
       source_id, manga_url, in_library, date_added,
       title, author, artist, description, genres, status, thumbnail_url,
       category_ids_json, revision, seq, edited_at, updated_by
     )
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)
     ON CONFLICT(source_id, manga_url) DO UPDATE SET
       in_library = excluded.in_library,
       date_added = CASE WHEN excluded.date_added > 0 THEN excluded.date_added ELSE library_entries.date_added END,
       title = CASE WHEN length(excluded.title) > 0 THEN excluded.title ELSE library_entries.title END,
       author = COALESCE(excluded.author, library_entries.author),
       artist = COALESCE(excluded.artist, library_entries.artist),
       description = COALESCE(excluded.description, library_entries.description),
       genres = COALESCE(excluded.genres, library_entries.genres),
       status = CASE WHEN excluded.status != 0 THEN excluded.status ELSE library_entries.status END,
       thumbnail_url = COALESCE(excluded.thumbnail_url, library_entries.thumbnail_url),
       category_ids_json = excluded.category_ids_json,
       revision = library_entries.revision + 1,
       seq = excluded.seq,
       edited_at = excluded.edited_at,
       updated_by = excluded.updated_by
     WHERE library_entries.revision = ?
     RETURNING *`,
  ).bind(
    change.sourceId,
    change.mangaUrl,
    inLibraryInt,
    dateAdded,
    change.title ?? "",
    change.author ?? null,
    change.artist ?? null,
    change.description ?? null,
    change.genres ?? null,
    Math.trunc(change.status ?? 0),
    change.thumbnailUrl ?? null,
    categoryIdsJson,
    nextSeq,
    adjustedEditedAt,
    device.deviceId,
    baseRevision,
  );
}

export async function applyLibraryChange(
  env: Env,
  device: AuthenticatedDevice,
  change: LibraryChangeInput,
  clientNow: number,
  serverNow: number,
): Promise<LibraryChangeResult> {
  // First sync should never push non-library untouched entries over active library rows.
  if (change.isFirstSync && !change.inLibrary) {
    return resolveEmptyFirstSyncLibrary(env, device, change);
  }

  const nextSeq = await allocateNextSeq(env);

  // Fast path: new row OR matching server revision checked atomically inside SQL.
  const upsertResult = await buildLibraryUpsertStatement(
    env,
    device,
    change,
    nextSeq,
    clientNow,
    serverNow,
  ).run<StoredLibraryRow>();

  const accepted = upsertResult.results?.[0];
  if (accepted) {
    return {
      sourceId: change.sourceId,
      mangaUrl: change.mangaUrl,
      status: "accepted",
      record: mapLibraryRowToRecord(accepted),
    };
  }

  return resolveLibraryConflict(env, device, change, nextSeq, clientNow, serverNow);
}

export async function resolveLibraryConflict(
  env: Env,
  device: AuthenticatedDevice,
  change: LibraryChangeInput,
  nextSeq: number,
  clientNow: number,
  serverNow: number,
): Promise<LibraryChangeResult> {
  const inLibraryInt = change.inLibrary ? 1 : 0;
  const dateAdded = Math.max(0, Math.trunc(change.dateAdded));
  const normalizedCategoryIds = change.inLibrary ? normalizeCategoryIds(change.categoryIds) : [];
  const categoryIdsJson = JSON.stringify(normalizedCategoryIds);
  const adjustedEditedAt = adjustClientTimestamp(change.editedAt, clientNow, serverNow);

  // Real conflict: read existing row, resolve by server-corrected timestamp, and log loser.
  const existing = await env.DB.prepare(
    `SELECT * FROM library_entries WHERE source_id = ? AND manga_url = ?`,
  )
    .bind(change.sourceId, change.mangaUrl)
    .first<StoredLibraryRow>();

  if (!existing) {
    throw new Error("Conditional library upsert returned 0 rows, but existing row was not found");
  }

  const clientWins =
    adjustedEditedAt > existing.edited_at ||
    (adjustedEditedAt === existing.edited_at &&
      adjustedEditedAt > 0 &&
      device.deviceId > existing.updated_by);

  const entityKey = `${change.sourceId}|${change.mangaUrl}`;

  if (clientWins) {
    const [updateRes] = await env.DB.batch<StoredLibraryRow>([
      env.DB.prepare(
        `UPDATE library_entries
         SET in_library = ?,
             date_added = CASE WHEN ? > 0 THEN ? ELSE date_added END,
             title = CASE WHEN length(?) > 0 THEN ? ELSE title END,
             author = COALESCE(?, author),
             artist = COALESCE(?, artist),
             description = COALESCE(?, description),
             genres = COALESCE(?, genres),
             status = CASE WHEN ? != 0 THEN ? ELSE status END,
             thumbnail_url = COALESCE(?, thumbnail_url),
             category_ids_json = ?,
             revision = revision + 1,
             seq = ?,
             edited_at = ?,
             updated_by = ?
         WHERE source_id = ? AND manga_url = ? AND revision = ?
         RETURNING *`,
      ).bind(
        inLibraryInt,
        dateAdded,
        dateAdded,
        change.title ?? "",
        change.title ?? "",
        change.author ?? null,
        change.artist ?? null,
        change.description ?? null,
        change.genres ?? null,
        Math.trunc(change.status ?? 0),
        Math.trunc(change.status ?? 0),
        change.thumbnailUrl ?? null,
        categoryIdsJson,
        nextSeq,
        adjustedEditedAt,
        device.deviceId,
        change.sourceId,
        change.mangaUrl,
        existing.revision,
      ),
      env.DB.prepare(
        `INSERT INTO library_conflict_log (
           entity_type, entity_key, winner_device_id, loser_device_id,
           winner_revision, loser_payload_json, loser_edited_at, resolved_at
         )
         VALUES ('library', ?, ?, ?, ?, ?, ?, ?)`,
      ).bind(
        entityKey,
        device.deviceId,
        existing.updated_by,
        existing.revision + 1,
        JSON.stringify(mapLibraryRowToRecord(existing)),
        existing.edited_at,
        serverNow,
      ),
    ]);

    const updated = updateRes.results?.[0];
    if (updated) {
      return {
        sourceId: change.sourceId,
        mangaUrl: change.mangaUrl,
        status: "conflict_client_won",
        record: mapLibraryRowToRecord(updated),
      };
    }
  }

  await env.DB.prepare(
    `INSERT INTO library_conflict_log (
       entity_type, entity_key, winner_device_id, loser_device_id,
       winner_revision, loser_payload_json, loser_edited_at, resolved_at
     )
     VALUES ('library', ?, ?, ?, ?, ?, ?, ?)`,
  )
    .bind(
      entityKey,
      existing.updated_by,
      device.deviceId,
      existing.revision,
      JSON.stringify({
        inLibrary: change.inLibrary,
        dateAdded,
        title: change.title,
        categoryIds: normalizedCategoryIds,
      }),
      adjustedEditedAt,
      serverNow,
    )
    .run();

  return {
    sourceId: change.sourceId,
    mangaUrl: change.mangaUrl,
    status: "conflict_server_won",
    record: mapLibraryRowToRecord(existing),
  };
}

/**
 * Applies a category create/rename/reorder/delete operation keyed by permanent `syncId`.
 * Renaming updates `name` while keeping `syncId` constant; deletions set `deleted = 1` tombstones.
 */
export async function resolveEmptyFirstSyncCategory(
  env: Env,
  device: AuthenticatedDevice,
  change: CategoryChangeInput,
): Promise<CategoryChangeResult> {
  const sortOrder = Math.trunc(change.sortOrder);
  const flags = Math.trunc(change.flags);
  const existing = await env.DB.prepare(
    `SELECT * FROM sync_categories WHERE sync_id = ?`,
  )
    .bind(change.syncId)
    .first<StoredCategoryRow>();

  return {
    syncId: change.syncId,
    status: "ignored_empty",
    record: existing
      ? mapCategoryRowToRecord(existing)
      : {
          name: change.name,
          sortOrder,
          flags,
          deleted: true,
          revision: 0,
          seq: 0,
          editedAt: 0,
          updatedBy: device.deviceId,
        },
  };
}

export function buildCategoryUpsertStatement(
  env: Env,
  device: AuthenticatedDevice,
  change: CategoryChangeInput,
  nextSeq: number,
  clientNow: number,
  serverNow: number,
): D1PreparedStatement {
  const deletedInt = change.deleted ? 1 : 0;
  const sortOrder = Math.trunc(change.sortOrder);
  const flags = Math.trunc(change.flags);
  const baseRevision = Math.max(0, Math.trunc(change.baseRevision));
  const adjustedEditedAt = adjustClientTimestamp(change.editedAt, clientNow, serverNow);

  return env.DB.prepare(
    `INSERT INTO sync_categories (
       sync_id, name, sort_order, flags, deleted, revision, seq, edited_at, updated_by
     )
     VALUES (?, ?, ?, ?, ?, 1, ?, ?, ?)
     ON CONFLICT(sync_id) DO UPDATE SET
       name = excluded.name,
       sort_order = excluded.sort_order,
       flags = excluded.flags,
       deleted = excluded.deleted,
       revision = sync_categories.revision + 1,
       seq = excluded.seq,
       edited_at = excluded.edited_at,
       updated_by = excluded.updated_by
     WHERE sync_categories.revision = ?
     RETURNING *`,
  ).bind(
    change.syncId,
    change.name,
    sortOrder,
    flags,
    deletedInt,
    nextSeq,
    adjustedEditedAt,
    device.deviceId,
    baseRevision,
  );
}

export async function applyCategoryChange(
  env: Env,
  device: AuthenticatedDevice,
  change: CategoryChangeInput,
  clientNow: number,
  serverNow: number,
): Promise<CategoryChangeResult> {
  if (change.isFirstSync && change.deleted) {
    return resolveEmptyFirstSyncCategory(env, device, change);
  }

  const nextSeq = await allocateNextSeq(env);

  const upsertResult = await buildCategoryUpsertStatement(
    env,
    device,
    change,
    nextSeq,
    clientNow,
    serverNow,
  ).run<StoredCategoryRow>();

  const accepted = upsertResult.results?.[0];
  if (accepted) {
    return {
      syncId: change.syncId,
      status: "accepted",
      record: mapCategoryRowToRecord(accepted),
    };
  }

  return resolveCategoryConflict(env, device, change, nextSeq, clientNow, serverNow);
}

export async function resolveCategoryConflict(
  env: Env,
  device: AuthenticatedDevice,
  change: CategoryChangeInput,
  nextSeq: number,
  clientNow: number,
  serverNow: number,
): Promise<CategoryChangeResult> {
  const deletedInt = change.deleted ? 1 : 0;
  const sortOrder = Math.trunc(change.sortOrder);
  const flags = Math.trunc(change.flags);
  const adjustedEditedAt = adjustClientTimestamp(change.editedAt, clientNow, serverNow);

  const existing = await env.DB.prepare(
    `SELECT * FROM sync_categories WHERE sync_id = ?`,
  )
    .bind(change.syncId)
    .first<StoredCategoryRow>();

  if (!existing) {
    throw new Error("Conditional category upsert returned 0 rows, but existing row was not found");
  }

  const clientWins =
    adjustedEditedAt > existing.edited_at ||
    (adjustedEditedAt === existing.edited_at &&
      adjustedEditedAt > 0 &&
      device.deviceId > existing.updated_by);

  if (clientWins) {
    const [updateRes] = await env.DB.batch<StoredCategoryRow>([
      env.DB.prepare(
        `UPDATE sync_categories
         SET name = ?,
             sort_order = ?,
             flags = ?,
             deleted = ?,
             revision = revision + 1,
             seq = ?,
             edited_at = ?,
             updated_by = ?
         WHERE sync_id = ? AND revision = ?
         RETURNING *`,
      ).bind(
        change.name,
        sortOrder,
        flags,
        deletedInt,
        nextSeq,
        adjustedEditedAt,
        device.deviceId,
        change.syncId,
        existing.revision,
      ),
      env.DB.prepare(
        `INSERT INTO library_conflict_log (
           entity_type, entity_key, winner_device_id, loser_device_id,
           winner_revision, loser_payload_json, loser_edited_at, resolved_at
         )
         VALUES ('category', ?, ?, ?, ?, ?, ?, ?)`,
      ).bind(
        change.syncId,
        device.deviceId,
        existing.updated_by,
        existing.revision + 1,
        JSON.stringify(mapCategoryRowToRecord(existing)),
        existing.edited_at,
        serverNow,
      ),
    ]);

    const updated = updateRes.results?.[0];
    if (updated) {
      return {
        syncId: change.syncId,
        status: "conflict_client_won",
        record: mapCategoryRowToRecord(updated),
      };
    }
  }

  await env.DB.prepare(
    `INSERT INTO library_conflict_log (
       entity_type, entity_key, winner_device_id, loser_device_id,
       winner_revision, loser_payload_json, loser_edited_at, resolved_at
     )
     VALUES ('category', ?, ?, ?, ?, ?, ?, ?)`,
  )
    .bind(
      change.syncId,
      existing.updated_by,
      device.deviceId,
      existing.revision,
      JSON.stringify({
        name: change.name,
        sortOrder,
        flags,
        deleted: change.deleted,
      }),
      adjustedEditedAt,
      serverNow,
    )
    .run();

  return {
    syncId: change.syncId,
    status: "conflict_server_won",
    record: mapCategoryRowToRecord(existing),
  };
}
