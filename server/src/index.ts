import { authenticateRequest } from "./auth";
import { applyProgressChange } from "./conflict";
import {
  applyCategoryChange,
  applyLibraryChange,
  mapCategoryRowToRecord,
  mapLibraryRowToRecord,
} from "./libraryConflict";
import type {
  Env,
  PullResponseBody,
  PushRequestBody,
  PushResponseBody,
  StoredCategoryRow,
  StoredLibraryRow,
  StoredProgressRow,
} from "./types";

/** Safe batch cap tuned for Cloudflare D1 free plan (max 50 queries/invocation, 10 ms CPU). */
const MAX_PUSH_BATCH = 10;
const MAX_PULL_LIMIT = 50;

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

      // Apply categories first, then library entries, then chapter progress.
      const categoryResults = [];
      for (const cat of categoryChanges) {
        categoryResults.push(await applyCategoryChange(env, device, cat, body.clientNow, serverNow));
      }

      const libraryResults = [];
      for (const lib of libraryChanges) {
        libraryResults.push(await applyLibraryChange(env, device, lib, body.clientNow, serverNow));
      }

      const results = [];
      for (const change of progressChanges) {
        results.push(await applyProgressChange(env, device, change, body.clientNow, serverNow));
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
