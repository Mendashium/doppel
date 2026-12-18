-- D1 database schema for Yokai personal sync (v1: progress, read, bookmark, long-strip position)

CREATE TABLE IF NOT EXISTS devices (
  device_id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  key_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  revoked_at INTEGER
);

CREATE TABLE IF NOT EXISTS sync_meta (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  last_seq INTEGER NOT NULL DEFAULT 0
);

INSERT OR IGNORE INTO sync_meta (id, last_seq) VALUES (1, 0);

CREATE TABLE IF NOT EXISTS chapter_progress (
  source_id INTEGER NOT NULL,
  manga_url TEXT NOT NULL,
  chapter_url TEXT NOT NULL,
  read INTEGER NOT NULL DEFAULT 0,
  bookmark INTEGER NOT NULL DEFAULT 0,
  page_number INTEGER NOT NULL DEFAULT 0,
  offset_fraction REAL NOT NULL DEFAULT 0.0,
  revision INTEGER NOT NULL,
  seq INTEGER NOT NULL,
  edited_at INTEGER NOT NULL,
  updated_by TEXT NOT NULL,
  PRIMARY KEY (source_id, manga_url, chapter_url)
);

CREATE INDEX IF NOT EXISTS idx_chapter_progress_seq
  ON chapter_progress(seq);

CREATE TABLE IF NOT EXISTS conflict_log (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  source_id INTEGER NOT NULL,
  manga_url TEXT NOT NULL,
  chapter_url TEXT NOT NULL,
  winner_device_id TEXT NOT NULL,
  loser_device_id TEXT NOT NULL,
  winner_revision INTEGER NOT NULL,
  loser_read INTEGER NOT NULL,
  loser_bookmark INTEGER NOT NULL,
  loser_page_number INTEGER NOT NULL,
  loser_offset_fraction REAL NOT NULL,
  loser_edited_at INTEGER NOT NULL,
  resolved_at INTEGER NOT NULL
);

-- Stage 4: Library entries (additions, removal markers, assigned permanent category IDs)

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
