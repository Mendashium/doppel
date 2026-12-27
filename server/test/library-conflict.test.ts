import { describe, expect, it } from "vitest";
import { sha256Hex } from "../src/auth";
import { applyProgressChange } from "../src/conflict";
import worker from "../src/index";
import { applyCategoryChange, applyLibraryChange } from "../src/libraryConflict";
import { makeChange, makeTestEnv, PC_DEVICE, PHONE_DEVICE } from "./fixtures";
import type {
  CategoryChangeInput,
  LibraryChangeInput,
  PullResponseBody,
  PushResponseBody,
} from "../src/types";

function makeLibraryChange(overrides: Partial<LibraryChangeInput> = {}): LibraryChangeInput {
  return {
    sourceId: 2001,
    mangaUrl: "/manga/omniscient-reader",
    inLibrary: true,
    dateAdded: 1_700_000_000_000,
    title: "Omniscient Reader",
    author: "singNsong",
    artist: "Sleepy-C",
    description: "Reader survives the apocalypse.",
    genres: "Action, Fantasy",
    status: 1,
    thumbnailUrl: "https://example.org/cover.jpg",
    categoryIds: [],
    baseRevision: 0,
    editedAt: 1_700_000_000_000,
    isFirstSync: false,
    ...overrides,
  };
}

function makeCategoryChange(overrides: Partial<CategoryChangeInput> = {}): CategoryChangeInput {
  return {
    syncId: "cat-uuid-1",
    name: "Reading",
    sortOrder: 0,
    flags: 0,
    deleted: false,
    baseRevision: 0,
    editedAt: 1_700_000_000_000,
    isFirstSync: false,
    ...overrides,
  };
}

describe("Library additions, removals, and conflict resolution", () => {
  it("adds, removes via deletion marker, and re-adds a library entry cleanly", async () => {
    const env = makeTestEnv();

    const added = await applyLibraryChange(
      env,
      PC_DEVICE,
      makeLibraryChange({ categoryIds: ["legacy:action"], editedAt: 10_000 }),
      10_000,
      10_000,
    );
    expect(added.status).toBe("accepted");
    expect(added.record.inLibrary).toBe(true);
    expect(added.record.categoryIds).toEqual(["legacy:action"]);
    expect(added.record.revision).toBe(1);

    // Removal keeps the row as a deletion marker (`inLibrary = false`) and clears categoryIds
    const removed = await applyLibraryChange(
      env,
      PHONE_DEVICE,
      makeLibraryChange({
        inLibrary: false,
        categoryIds: ["legacy:action"],
        baseRevision: 1,
        editedAt: 20_000,
      }),
      20_000,
      20_000,
    );
    expect(removed.status).toBe("accepted");
    expect(removed.record.inLibrary).toBe(false);
    expect(removed.record.categoryIds).toEqual([]);
    expect(removed.record.revision).toBe(2);

    // Re-add bumps revision to 3
    const readded = await applyLibraryChange(
      env,
      PC_DEVICE,
      makeLibraryChange({
        inLibrary: true,
        categoryIds: ["cat-2"],
        baseRevision: 2,
        editedAt: 30_000,
      }),
      30_000,
      30_000,
    );
    expect(readded.status).toBe("accepted");
    expect(readded.record.inLibrary).toBe(true);
    expect(readded.record.categoryIds).toEqual(["cat-2"]);
    expect(readded.record.revision).toBe(3);
  });

  it("resolves offline add vs removal conflict by corrected edit time and logs loser", async () => {
    const env = makeTestEnv();

    await applyLibraryChange(
      env,
      PC_DEVICE,
      makeLibraryChange({ inLibrary: true, editedAt: 10_000 }),
      10_000,
      10_000,
    );
    // PC removes at t=20_000 -> revision 2
    await applyLibraryChange(
      env,
      PC_DEVICE,
      makeLibraryChange({ inLibrary: false, baseRevision: 1, editedAt: 20_000 }),
      20_000,
      20_000,
    );

    // Phone offline edit at t=15_000 with stale baseRevision=1 -> server (removal at 20_000) wins!
    const olderPhoneEdit = await applyLibraryChange(
      env,
      PHONE_DEVICE,
      makeLibraryChange({
        inLibrary: true,
        categoryIds: ["cat-1"],
        baseRevision: 1,
        editedAt: 15_000,
      }),
      25_000,
      25_000,
    );
    expect(olderPhoneEdit.status).toBe("conflict_server_won");
    expect(olderPhoneEdit.record.inLibrary).toBe(false);

    // Phone newer re-add at t=26_000 with stale baseRevision=1 -> client wins!
    const newerPhoneEdit = await applyLibraryChange(
      env,
      PHONE_DEVICE,
      makeLibraryChange({
        inLibrary: true,
        categoryIds: ["cat-1"],
        baseRevision: 1,
        editedAt: 26_000,
      }),
      30_000,
      30_000,
    );
    expect(newerPhoneEdit.status).toBe("conflict_client_won");
    expect(newerPhoneEdit.record.inLibrary).toBe(true);
    expect(newerPhoneEdit.record.revision).toBe(3);

    const logCount = await env.DB.prepare(
      "SELECT COUNT(*) as cnt FROM library_conflict_log WHERE entity_type = 'library'",
    ).first<{ cnt: number }>();
    expect(logCount?.cnt).toBe(2);
  });

  it("ignores non-library rows during first sync without overwriting an active favorite", async () => {
    const env = makeTestEnv();

    await applyLibraryChange(
      env,
      PC_DEVICE,
      makeLibraryChange({ inLibrary: true, editedAt: 50_000 }),
      50_000,
      50_000,
    );

    const ignored = await applyLibraryChange(
      env,
      PHONE_DEVICE,
      makeLibraryChange({ inLibrary: false, editedAt: 0, isFirstSync: true }),
      90_000,
      90_000,
    );
    expect(ignored.status).toBe("ignored_empty");
    expect(ignored.record.inLibrary).toBe(true);
  });
});

describe("Categories permanent IDs, renames, deletions, and unified pull pagination", () => {
  it("preserves permanent category syncId across renames and deletes via tombstone", async () => {
    const env = makeTestEnv();

    const created = await applyCategoryChange(
      env,
      PC_DEVICE,
      makeCategoryChange({ syncId: "legacy:action", name: "Action", sortOrder: 1, editedAt: 10_000 }),
      10_000,
      10_000,
    );
    expect(created.status).toBe("accepted");
    expect(created.record.name).toBe("Action");

    // Renaming keeps exact same syncId and advances revision
    const renamed = await applyCategoryChange(
      env,
      PHONE_DEVICE,
      makeCategoryChange({
        syncId: "legacy:action",
        name: "Top Action",
        sortOrder: 0,
        baseRevision: 1,
        editedAt: 20_000,
      }),
      20_000,
      20_000,
    );
    expect(renamed.status).toBe("accepted");
    expect(renamed.syncId).toBe("legacy:action");
    expect(renamed.record.name).toBe("Top Action");
    expect(renamed.record.revision).toBe(2);

    // Deleting sets deleted=true tombstone
    const deleted = await applyCategoryChange(
      env,
      PC_DEVICE,
      makeCategoryChange({
        syncId: "legacy:action",
        name: "Top Action",
        deleted: true,
        baseRevision: 2,
        editedAt: 30_000,
      }),
      30_000,
      30_000,
    );
    expect(deleted.status).toBe("accepted");
    expect(deleted.record.deleted).toBe(true);
    expect(deleted.record.revision).toBe(3);
  });

  it("paginates across category, library, and progress streams without skipping items", async () => {
    const env = makeTestEnv();
    const pcToken = "pc-library-token-0123456789abcdef";
    const phoneToken = "phone-library-token-0123456789abcd";

    await env.DB.prepare(
      "INSERT INTO devices (device_id, name, key_hash, created_at) VALUES (?, ?, ?, ?)",
    )
      .bind("dev_pc", "Windows PC", await sha256Hex(pcToken), 1000)
      .run();
    await env.DB.prepare(
      "INSERT INTO devices (device_id, name, key_hash, created_at) VALUES (?, ?, ?, ?)",
    )
      .bind("dev_phone", "Android Phone", await sha256Hex(phoneToken), 1000)
      .run();

    // Push 1 category, 1 library entry, and 2 progress items in one batch
    const now = Date.now();
    const pushRes = await worker.fetch(
      new Request("https://sync.test/sync/push", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${pcToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          clientNow: now,
          categoryChanges: [makeCategoryChange({ syncId: "cat-reading", name: "Reading", editedAt: now })],
          libraryChanges: [makeLibraryChange({ categoryIds: ["cat-reading"], editedAt: now })],
          changes: [
            makeChange({ chapterUrl: "/c/1", pageNumber: 5, editedAt: now }),
            makeChange({ chapterUrl: "/c/2", read: true, pageNumber: 20, editedAt: now }),
          ],
        }),
      }),
      env,
    );
    expect(pushRes.status).toBe(200);
    const pushJson = (await pushRes.json()) as PushResponseBody;
    expect(pushJson.categoryResults).toHaveLength(1);
    expect(pushJson.libraryResults).toHaveLength(1);
    expect(pushJson.results).toHaveLength(2);

    // Pull with limit=2 across the 4 interleaved seq records (1..4) -> 2 pages, 0 skipped!
    const page1Res = await worker.fetch(
      new Request("https://sync.test/sync/pull?after_seq=0&limit=2", {
        headers: { Authorization: `Bearer ${phoneToken}` },
      }),
      env,
    );
    const page1 = (await page1Res.json()) as PullResponseBody;
    expect(page1.hasMore).toBe(true);
    expect(page1.latestSeq).toBe(2);
    expect(page1.categoryChanges).toHaveLength(1);
    expect(page1.libraryChanges).toHaveLength(1);
    expect(page1.changes).toHaveLength(0);

    const page2Res = await worker.fetch(
      new Request(`https://sync.test/sync/pull?after_seq=${page1.latestSeq}&limit=2`, {
        headers: { Authorization: `Bearer ${phoneToken}` },
      }),
      env,
    );
    const page2 = (await page2Res.json()) as PullResponseBody;
    expect(page2.hasMore).toBe(false);
    expect(page2.latestSeq).toBe(4);
    expect(page2.changes).toHaveLength(2);

    // Extra sanity: direct progress push still works cleanly
    const extra = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({ chapterUrl: "/c/3", pageNumber: 1, editedAt: now + 10 }),
      now + 10,
      now + 10,
    );
    expect(extra.status).toBe("accepted");
  });

  it("handles a 25-item mixed batch in one push and preserves status on slim library updates", async () => {
    const env = makeTestEnv();
    const pcToken = "pc-batch-token-0123456789abcdef";
    const phoneToken = "phone-batch-token-0123456789abcd";

    await env.DB.prepare(
      "INSERT INTO devices (device_id, name, key_hash, created_at) VALUES (?, ?, ?, ?)",
    )
      .bind("dev_pc", "Windows PC", await sha256Hex(pcToken), 1000)
      .run();
    await env.DB.prepare(
      "INSERT INTO devices (device_id, name, key_hash, created_at) VALUES (?, ?, ?, ?)",
    )
      .bind("dev_phone", "Android Phone", await sha256Hex(phoneToken), 1000)
      .run();

    const now = 600_000;

    // Seed an entry with status = 2 (completed)
    await worker.fetch(
      new Request("https://sync.test/sync/push", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${pcToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          clientNow: now,
          libraryChanges: [
            {
              sourceId: 5,
              mangaUrl: "/m/status-keep",
              inLibrary: true,
              dateAdded: now,
              title: "Keep Status",
              status: 2,
              categoryIds: [],
              baseRevision: 0,
              editedAt: now,
            },
          ],
        }),
      }),
      env,
    );

    // Push a 25-item batch: 1 category, 1 slim library update (status=0), and 23 progress changes
    const changes = Array.from({ length: 23 }, (_, i) => ({
      sourceId: 5,
      mangaUrl: "/m/status-keep",
      chapterUrl: `/c/${i + 1}`,
      read: true,
      bookmark: false,
      pageNumber: i + 1,
      offsetFraction: 0.5,
      baseRevision: 0,
      editedAt: now + 50 + i,
    }));

    const batchRes = await worker.fetch(
      new Request("https://sync.test/sync/push", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${phoneToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          clientNow: now + 100,
          categoryChanges: [
            {
              syncId: "cat-batch-1",
              name: "Batch Cat",
              sortOrder: 0,
              flags: 0,
              deleted: false,
              baseRevision: 0,
              editedAt: now + 40,
            },
          ],
          libraryChanges: [
            {
              sourceId: 5,
              mangaUrl: "/m/status-keep",
              inLibrary: true,
              dateAdded: now,
              title: "Keep Status",
              status: 0,
              categoryIds: ["cat-batch-1"],
              baseRevision: 1,
              editedAt: now + 45,
            },
          ],
          changes,
        }),
      }),
      env,
    );
    expect(batchRes.status).toBe(200);
    const batchJson = (await batchRes.json()) as PushResponseBody;
    expect(batchJson.categoryResults).toHaveLength(1);
    expect(batchJson.libraryResults).toHaveLength(1);
    expect(batchJson.results).toHaveLength(23);
    expect(batchJson.libraryResults[0].status).toBe("accepted");
    expect(batchJson.libraryResults[0].record.status).toBe(2);
    expect(batchJson.libraryResults[0].record.categoryIds).toEqual(["cat-batch-1"]);
    expect(batchJson.results.every((r) => r.status === "accepted")).toBe(true);
    expect(batchJson.results[22].record.seq).toBe(26);
  });
});
