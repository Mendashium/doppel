export interface Env {
  DB: D1Database;
}

export interface AuthenticatedDevice {
  deviceId: string;
  name: string;
}

export interface ProgressChangeInput {
  sourceId: number;
  mangaUrl: string;
  chapterUrl: string;
  read: boolean;
  bookmark: boolean;
  pageNumber: number;
  offsetFraction: number;
  baseRevision: number;
  /** Device-local edit timestamp in epoch ms (0 when pre-sync/untouched). */
  editedAt: number;
  isFirstSync?: boolean;
}

export interface PushRequestBody {
  clientNow: number;
  changes: ProgressChangeInput[];
}

export interface StoredProgressRow {
  source_id: number;
  manga_url: string;
  chapter_url: string;
  read: number;
  bookmark: number;
  page_number: number;
  offset_fraction: number;
  revision: number;
  seq: number;
  edited_at: number;
  updated_by: string;
}

export interface ProgressChangeResult {
  sourceId: number;
  mangaUrl: string;
  chapterUrl: string;
  status: "accepted" | "conflict_client_won" | "conflict_server_won" | "ignored_empty";
  record: {
    read: boolean;
    bookmark: boolean;
    pageNumber: number;
    offsetFraction: number;
    revision: number;
    seq: number;
    editedAt: number;
    updatedBy: string;
  };
}

export interface PushResponseBody {
  serverNow: number;
  results: ProgressChangeResult[];
}

export interface PullResponseBody {
  serverNow: number;
  latestSeq: number;
  hasMore: boolean;
  changes: Array<{
    sourceId: number;
    mangaUrl: string;
    chapterUrl: string;
    read: boolean;
    bookmark: boolean;
    pageNumber: number;
    offsetFraction: number;
    revision: number;
    seq: number;
    editedAt: number;
    updatedBy: string;
  }>;
}
