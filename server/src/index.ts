import { authenticateRequest } from "./auth";
import {
  allocateSeqBlock,
  buildProgressUpsertStatement,
  isEmptyProgress,
  mapProgressRowToResult,
  resolveEmptyFirstSyncProgress,
  resolveProgressConflict,
} from "./conflict";
import {
  buildCategoryUpsertStatement,
  buildLibraryUpsertStatement,
  mapCategoryRowToRecord,
  mapLibraryRowToRecord,
  resolveCategoryConflict,
  resolveEmptyFirstSyncCategory,
  resolveEmptyFirstSyncLibrary,
  resolveLibraryConflict,
} from "./libraryConflict";
import type {
  CategoryChangeResult,
  Env,
  LibraryChangeResult,
  ProgressChangeResult,
  PullResponseBody,
  PushRequestBody,
  PushResponseBody,
  StoredCategoryRow,
  StoredLibraryRow,
  StoredProgressRow,
} from "./types";

/** Safe batch cap tuned for Cloudflare D1 free plan (max 50 queries/invocation, 10 ms CPU). */
const MAX_PUSH_BATCH = 25;
const MAX_PULL_LIMIT = 100;

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8" },
  });
}

function mapStoredRow(row: StoredProgressRow) {
  return {
    sourceId: row.source_id,
    mangaUrl: row.manga_url,
    chapterUrl: row.chapter_url,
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

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const serverNow = Date.now();

    if (request.method === "GET" && url.pathname === "/sync/health") {
      return jsonResponse({ ok: true, serverNow });
    }

    const device = await authenticateRequest(request, env);
    if (!device) {
      return jsonResponse({ error: "Unauthorized" }, 401);
    }

    if (request.method === "GET" && url.pathname === "/sync/pull") {
      const afterSeq = Math.max(0, Number(url.searchParams.get("after_seq") ?? "0") || 0);
      const requestedLimit = Number(url.searchParams.get("limit") ?? `${MAX_PULL_LIMIT}`) || MAX_PULL_LIMIT;
      const limit = Math.min(Math.max(1, requestedLimit), MAX_PULL_LIMIT);

      // Query all three streams with shared monotonic seq and merge-sort globally
      // so pagination never skips records across streams.
      const [progressQuery, libraryQuery, categoryQuery] = await Promise.all([
        env.DB.prepare(
          `SELECT source_id, manga_url, chapter_url, read, bookmark, page_number, offset_fraction,
                  revision, seq, edited_at, updated_by
           FROM chapter_progress
           WHERE seq > ?
           ORDER BY seq ASC
           LIMIT ?`,
        )
          .bind(afterSeq, limit + 1)
          .all<StoredProgressRow>(),
        env.DB.prepare(
          `SELECT * FROM library_entries WHERE seq > ? ORDER BY seq ASC LIMIT ?`,
        )
          .bind(afterSeq, limit + 1)
          .all<StoredLibraryRow>(),
        env.DB.prepare(
          `SELECT * FROM sync_categories WHERE seq > ? ORDER BY seq ASC LIMIT ?`,
        )
          .bind(afterSeq, limit + 1)
          .all<StoredCategoryRow>(),
      ]);

      type TaggedEvent =
        | { kind: "progress"; seq: number; value: ReturnType<typeof mapStoredRow> }
        | {
            kind: "library";
            seq: number;
            value: ReturnType<typeof mapLibraryRowToRecord> & { sourceId: number; mangaUrl: string };
          }
        | {
            kind: "category";
            seq: number;
            value: ReturnType<typeof mapCategoryRowToRecord> & { syncId: string };
          };

      const combined: TaggedEvent[] = [
        ...(progressQuery.results ?? []).map((row) => ({
          kind: "progress" as const,
          seq: row.seq,
          value: mapStoredRow(row),
        })),
        ...(libraryQuery.results ?? []).map((row) => ({
          kind: "library" as const,
          seq: row.seq,
          value: {
            sourceId: row.source_id,
            mangaUrl: row.manga_url,
            ...mapLibraryRowToRecord(row),
          },
        })),
        ...(categoryQuery.results ?? []).map((row) => ({
          kind: "category" as const,
          seq: row.seq,
          value: {
            syncId: row.sync_id,
            ...mapCategoryRowToRecord(row),
          },
        })),
      ].sort((a, b) => a.seq - b.seq);

      const hasMore = combined.length > limit;
      const pageItems = hasMore ? combined.slice(0, limit) : combined;
      const latestSeq = pageItems.length > 0 ? pageItems[pageItems.length - 1].seq : afterSeq;

      const changes: PullResponseBody["changes"] = [];
      const libraryChanges: PullResponseBody["libraryChanges"] = [];
      const categoryChanges: PullResponseBody["categoryChanges"] = [];

      for (const item of pageItems) {
        if (item.kind === "progress") changes.push(item.value);
        else if (item.kind === "library") libraryChanges.push(item.value);
        else categoryChanges.push(item.value);
      }

      const body: PullResponseBody = {
        serverNow,
        latestSeq,
        hasMore,
        changes,
        libraryChanges,
        categoryChanges,
      };
      return jsonResponse(body);
    }

    if (request.method === "POST" && url.pathname === "/sync/push") {
      let body: PushRequestBody;
      try {
        body = (await request.json()) as PushRequestBody;
      } catch {
        return jsonResponse({ error: "Invalid JSON payload" }, 400);
      }

      const progressChanges = body?.changes ?? [];
      const libraryChanges = body?.libraryChanges ?? [];
      const categoryChanges = body?.categoryChanges ?? [];

      if (
        typeof body?.clientNow !== "number" ||
        !Array.isArray(progressChanges) ||
        !Array.isArray(libraryChanges) ||
        !Array.isArray(categoryChanges)
      ) {
        return jsonResponse(
          { error: "Expected clientNow and valid changes/libraryChanges/categoryChanges arrays" },
          400,
        );
      }

      const totalBatch = progressChanges.length + libraryChanges.length + categoryChanges.length;
      if (totalBatch > MAX_PUSH_BATCH) {
        return jsonResponse(
          { error: `Combined batch (${totalBatch}) exceeds MAX_PUSH_BATCH (${MAX_PUSH_BATCH})` },
          400,
        );
      }

      // Batch all fast-path conditional upserts in one D1 round trip with a single seq allocation.
      type UpsertSlot =
        | { kind: "category"; outIndex: number; change: (typeof categoryChanges)[number]; seq: number }
        | { kind: "library"; outIndex: number; change: (typeof libraryChanges)[number]; seq: number }
        | { kind: "progress"; outIndex: number; change: (typeof progressChanges)[number]; seq: number };

      const categoryResults = new Array<CategoryChangeResult>(categoryChanges.length);
      const libraryResults = new Array<LibraryChangeResult>(libraryChanges.length);
      const results = new Array<ProgressChangeResult>(progressChanges.length);

      let seqNeededCount = 0;
      for (const cat of categoryChanges) {
        if (!(cat.isFirstSync && cat.deleted)) seqNeededCount++;
      }
      for (const lib of libraryChanges) {
        if (!(lib.isFirstSync && !lib.inLibrary)) seqNeededCount++;
      }
      for (const ch of progressChanges) {
        if (!(ch.isFirstSync && isEmptyProgress(ch))) seqNeededCount++;
      }

      let nextSeq = await allocateSeqBlock(env, seqNeededCount);
      const batchSlots: UpsertSlot[] = [];
      const batchStmts: D1PreparedStatement[] = [];

      for (let i = 0; i < categoryChanges.length; i++) {
        const cat = categoryChanges[i];
        if (cat.isFirstSync && cat.deleted) {
          categoryResults[i] = await resolveEmptyFirstSyncCategory(env, device, cat);
        } else {
          const seq = nextSeq++;
          batchSlots.push({ kind: "category", outIndex: i, change: cat, seq });
          batchStmts.push(buildCategoryUpsertStatement(env, device, cat, seq, body.clientNow, serverNow));
        }
      }

      for (let i = 0; i < libraryChanges.length; i++) {
        const lib = libraryChanges[i];
        if (lib.isFirstSync && !lib.inLibrary) {
          libraryResults[i] = await resolveEmptyFirstSyncLibrary(env, device, lib);
        } else {
          const seq = nextSeq++;
          batchSlots.push({ kind: "library", outIndex: i, change: lib, seq });
          batchStmts.push(buildLibraryUpsertStatement(env, device, lib, seq, body.clientNow, serverNow));
        }
      }

      for (let i = 0; i < progressChanges.length; i++) {
        const ch = progressChanges[i];
        if (ch.isFirstSync && isEmptyProgress(ch)) {
          results[i] = await resolveEmptyFirstSyncProgress(env, device, ch);
        } else {
          const seq = nextSeq++;
          batchSlots.push({ kind: "progress", outIndex: i, change: ch, seq });
          batchStmts.push(buildProgressUpsertStatement(env, device, ch, seq, body.clientNow, serverNow));
        }
      }

      if (batchStmts.length > 0) {
        const batchOut = await env.DB.batch(batchStmts);
        for (let idx = 0; idx < batchSlots.length; idx++) {
          const slot = batchSlots[idx];
          const firstRow = batchOut[idx]?.results?.[0];
          if (slot.kind === "category") {
            categoryResults[slot.outIndex] = firstRow
              ? {
                  syncId: slot.change.syncId,
                  status: "accepted",
                  record: mapCategoryRowToRecord(firstRow as unknown as StoredCategoryRow),
                }
              : await resolveCategoryConflict(env, device, slot.change, slot.seq, body.clientNow, serverNow);
          } else if (slot.kind === "library") {
            libraryResults[slot.outIndex] = firstRow
              ? {
                  sourceId: slot.change.sourceId,
                  mangaUrl: slot.change.mangaUrl,
                  status: "accepted",
                  record: mapLibraryRowToRecord(firstRow as unknown as StoredLibraryRow),
                }
              : await resolveLibraryConflict(env, device, slot.change, slot.seq, body.clientNow, serverNow);
          } else {
            results[slot.outIndex] = firstRow
              ? mapProgressRowToResult(slot.change, "accepted", firstRow as unknown as StoredProgressRow)
              : await resolveProgressConflict(env, device, slot.change, slot.seq, body.clientNow, serverNow);
          }
        }
      }

      const responseBody: PushResponseBody = {
        serverNow,
        results,
        libraryResults,
        categoryResults,
      };
      return jsonResponse(responseBody);
    }

    return jsonResponse({ error: "Not found" }, 404);
  },
};
