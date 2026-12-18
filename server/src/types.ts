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
  changes?: ProgressChangeInput[];
  libraryChanges?: LibraryChangeInput[];
  categoryChanges?: CategoryChangeInput[];
}

export interface LibraryChangeInput {
  sourceId: number;
  mangaUrl: string;
  inLibrary: boolean;
  dateAdded: number;
  title: string;
  author?: string | null;
  artist?: string | null;
  description?: string | null;
  genres?: string | null;
  status: number;
  thumbnailUrl?: string | null;
  categoryIds: string[];
  baseRevision: number;
  editedAt: number;
  isFirstSync?: boolean;
}

export interface StoredLibraryRow {
  source_id: number;
  manga_url: string;
  in_library: number;
  date_added: number;
  title: string;
  author: string | null;
  artist: string | null;
  description: string | null;
  genres: string | null;
  status: number;
  thumbnail_url: string | null;
  category_ids_json: string;
  revision: number;
  seq: number;
  edited_at: number;
  updated_by: string;
}

export interface LibraryRecordDto {
  inLibrary: boolean;
  dateAdded: number;
  title: string;
  author: string | null;
  artist: string | null;
  description: string | null;
  genres: string | null;
  status: number;
  thumbnailUrl: string | null;
  categoryIds: string[];
  revision: number;
  seq: number;
  editedAt: number;
  updatedBy: string;
}

export interface LibraryChangeResult {
  sourceId: number;
  mangaUrl: string;
  status: "accepted" | "conflict_client_won" | "conflict_server_won" | "ignored_empty";
  record: LibraryRecordDto;
}

export interface CategoryChangeInput {
  syncId: string;
  name: string;
  sortOrder: number;
  flags: number;
  deleted: boolean;
  baseRevision: number;
  editedAt: number;
  isFirstSync?: boolean;
}

export interface StoredCategoryRow {
  sync_id: string;
  name: string;
  sort_order: number;
  flags: number;
  deleted: number;
  revision: number;
  seq: number;
  edited_at: number;
  updated_by: string;
}

export interface CategoryRecordDto {
  name: string;
  sortOrder: number;
  flags: number;
  deleted: boolean;
  revision: number;
  seq: number;
  editedAt: number;
  updatedBy: string;
}

export interface CategoryChangeResult {
  syncId: string;
  status: "accepted" | "conflict_client_won" | "conflict_server_won" | "ignored_empty";
  record: CategoryRecordDto;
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
  libraryResults: LibraryChangeResult[];
  categoryResults: CategoryChangeResult[];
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
  libraryChanges: Array<
    LibraryRecordDto & {
      sourceId: number;
      mangaUrl: string;
    }
  >;
  categoryChanges: Array<
    CategoryRecordDto & {
      syncId: string;
    }
  >;
}
