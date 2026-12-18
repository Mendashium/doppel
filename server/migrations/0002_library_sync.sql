-- Additive Stage 4 migration for library entries, permanent-ID categories, and conflict log.
-- Safe to run against an existing D1 database containing Stage 3 progress tables.

CREATE TABLE IF NOT EXISTS library_entries (
  source_id INTEGER NOT NULL,
  manga_url TEXT NOT NULL,
  in_library INTEGER NOT NULL DEFAULT 1,
  date_added INTEGER NOT NULL DEFAULT 0,
  title TEXT NOT NULL DEFAULT '',
  author TEXT,
  artist TEXT,
  description TEXT,
  genres TEXT,
  status INTEGER NOT NULL DEFAULT 0,
  thumbnail_url TEXT,
  category_ids_json TEXT NOT NULL DEFAULT '[]',
  revision INTEGER NOT NULL,
  seq INTEGER NOT NULL,
  edited_at INTEGER NOT NULL,
  updated_by TEXT NOT NULL,
  PRIMARY KEY (source_id, manga_url)
);

CREATE INDEX IF NOT EXISTS idx_library_entries_seq
  ON library_entries(seq);

CREATE TABLE IF NOT EXISTS sync_categories (
  sync_id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  sort_order INTEGER NOT NULL DEFAULT 0,
  flags INTEGER NOT NULL DEFAULT 0,
  deleted INTEGER NOT NULL DEFAULT 0,
  revision INTEGER NOT NULL,
  seq INTEGER NOT NULL,
  edited_at INTEGER NOT NULL,
  updated_by TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sync_categories_seq
  ON sync_categories(seq);

CREATE TABLE IF NOT EXISTS library_conflict_log (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  entity_type TEXT NOT NULL,
  entity_key TEXT NOT NULL,
  winner_device_id TEXT NOT NULL,
  loser_device_id TEXT NOT NULL,
  winner_revision INTEGER NOT NULL,
  loser_payload_json TEXT NOT NULL,
  loser_edited_at INTEGER NOT NULL,
  resolved_at INTEGER NOT NULL
);
