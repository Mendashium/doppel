import { authenticateRequest } from "./auth";
import { applyProgressChange } from "./conflict";
import type {
  Env,
  PullResponseBody,
  PushRequestBody,
  PushResponseBody,
  StoredProgressRow,
} from "./types";

/** Safe batch cap tuned for Cloudflare D1 free plan (max 50 queries/invocation, 10 ms CPU). */
export const MAX_PUSH_BATCH = 10;
export const MAX_PULL_LIMIT = 50;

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

      const query = await env.DB.prepare(
        `SELECT source_id, manga_url, chapter_url, read, bookmark, page_number, offset_fraction,
                revision, seq, edited_at, updated_by
         FROM chapter_progress
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
      )
        .bind(afterSeq, limit + 1)
        .all<StoredProgressRow>();

      const allRows = query.results ?? [];
      const hasMore = allRows.length > limit;
      const pageRows = hasMore ? allRows.slice(0, limit) : allRows;
      const latestSeq = pageRows.length > 0 ? pageRows[pageRows.length - 1].seq : afterSeq;

      const body: PullResponseBody = {
        serverNow,
        latestSeq,
        hasMore,
        changes: pageRows.map(mapStoredRow),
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

      if (!Array.isArray(body?.changes) || typeof body.clientNow !== "number") {
        return jsonResponse({ error: "Expected clientNow (number) and changes (array)" }, 400);
      }
      if (body.changes.length > MAX_PUSH_BATCH) {
        return jsonResponse(
          { error: `Batch exceeds MAX_PUSH_BATCH (${MAX_PUSH_BATCH})` },
          400,
        );
      }

      const results = [];
      for (const change of body.changes) {
        results.push(
          await applyProgressChange(env, device, change, body.clientNow, serverNow),
        );
      }

      const responseBody: PushResponseBody = {
        serverNow,
        results,
      };
      return jsonResponse(responseBody);
    }

    return jsonResponse({ error: "Not found" }, 404);
  },
};
