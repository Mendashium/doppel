import { describe, expect, it } from "vitest";
import { sha256Hex } from "../src/auth";
import {
  adjustClientTimestamp,
  applyProgressChange,
  isEmptyProgress,
} from "../src/conflict";
import worker from "../src/index";
import { createTestD1Database } from "./d1-shim";
import type {
  AuthenticatedDevice,
  Env,
  ProgressChangeInput,
  PullResponseBody,
  PushResponseBody,
} from "../src/types";

export const PC_DEVICE: AuthenticatedDevice = { deviceId: "dev_pc", name: "Windows PC" };
export const PHONE_DEVICE: AuthenticatedDevice = { deviceId: "dev_phone", name: "Android Phone" };

export function makeTestEnv(): Env {
  return { DB: createTestD1Database() };
}

export function makeChange(overrides: Partial<ProgressChangeInput> = {}): ProgressChangeInput {
  return {
    sourceId: 1001,
    mangaUrl: "/manga/tower-of-god",
    chapterUrl: "/manga/tower-of-god/ch-1",
    read: false,
    bookmark: false,
    pageNumber: 0,
    offsetFraction: 0,
    baseRevision: 0,
    editedAt: 1_700_000_000_000,
    isFirstSync: false,
    ...overrides,
  };
}

describe("Timestamp clock-skew and empty checks", () => {
  it("adjusts skewed client timestamps to server time and preserves pre-sync zero", () => {
    expect(adjustClientTimestamp(0, 1_000_000, 1_000_000)).toBe(0);
    // Phone clock is 60s fast (+60_000 ms relative to server); serverNow = 500_000, clientNow = 560_000
    expect(adjustClientTimestamp(555_000, 560_000, 500_000)).toBe(495_000);
    // Clamps any timestamp claiming to be ahead of serverNow
    expect(adjustClientTimestamp(999_999, 500_000, 500_000)).toBe(500_000);
  });

  it("identifies empty progress accurately", () => {
    expect(isEmptyProgress(makeChange())).toBe(true);
    expect(isEmptyProgress(makeChange({ read: true }))).toBe(false);
    expect(isEmptyProgress(makeChange({ bookmark: true }))).toBe(false);
    expect(isEmptyProgress(makeChange({ pageNumber: 1 }))).toBe(false);
    expect(isEmptyProgress(makeChange({ offsetFraction: 0.25 }))).toBe(false);
  });
});

describe("Sync conflict resolution & first-sync rules", () => {
  it("accepts a brand new chapter cleanly with revision 1 and seq 1", async () => {
    const env = makeTestEnv();
    const res = await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ pageNumber: 4, offsetFraction: 0.35, bookmark: true, editedAt: 1_700_000_010_000 }),
      1_700_000_010_000,
      1_700_000_010_000,
    );

    expect(res.status).toBe("accepted");
    expect(res.record.revision).toBe(1);
    expect(res.record.seq).toBe(1);
    expect(res.record.pageNumber).toBe(4);
    expect(res.record.offsetFraction).toBeCloseTo(0.35);
    expect(res.record.bookmark).toBe(true);
    expect(res.record.updatedBy).toBe(PC_DEVICE.deviceId);
  });

  it("accepts a non-conflicting update and rereading when baseRevision matches server revision", async () => {
    const env = makeTestEnv();
    const first = await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ read: true, pageNumber: 20, offsetFraction: 0, editedAt: 1_000 }),
      1_000,
      1_000,
    );
    expect(first.record.revision).toBe(1);

    // Phone pulled revision 1 and later re-reads from page 2
    const reread = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({
        read: false,
        pageNumber: 2,
        offsetFraction: 0.4,
        baseRevision: 1,
        editedAt: 2_000,
      }),
      2_000,
      2_000,
    );

    expect(reread.status).toBe("accepted");
    expect(reread.record.revision).toBe(2);
    expect(reread.record.seq).toBe(2);
    expect(reread.record.read).toBe(false);
    expect(reread.record.pageNumber).toBe(2);
    expect(reread.record.offsetFraction).toBeCloseTo(0.4);

    const logs = await env.DB.prepare("SELECT COUNT(*) as cnt FROM conflict_log").first<{ cnt: number }>();
    expect(logs?.cnt).toBe(0);
  });

  it("resolves offline conflicting edits using server-corrected timestamps and records conflict_log", async () => {
    const env = makeTestEnv();
    // Initial revision 1 on server (editedAt = 10_000)
    await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ pageNumber: 5, offsetFraction: 0.2, editedAt: 10_000 }),
      10_000,
      10_000,
    );

    // PC pushes a newer edit (editedAt = 20_000) advancing server to revision 2
    await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ pageNumber: 12, offsetFraction: 0.75, baseRevision: 1, editedAt: 20_000 }),
      20_000,
      20_000,
    );

    // Phone edited OFFLINE with stale baseRevision=1 and a clock that is 1 hour fast,
    // actually at real server time 15_000 (older than PC's 20_000!).
    const stalePhoneEdit = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({
        pageNumber: 8,
        offsetFraction: 0.5,
        baseRevision: 1,
        editedAt: 15_000 + 3_600_000,
      }),
      25_000 + 3_600_000, // clientNow reveals +3_600_000 skew
      25_000,
    );

    // Corrected time 15_000 < 20_000 -> server (PC) wins!
    expect(stalePhoneEdit.status).toBe("conflict_server_won");
    expect(stalePhoneEdit.record.pageNumber).toBe(12);
    expect(stalePhoneEdit.record.offsetFraction).toBeCloseTo(0.75);
    expect(stalePhoneEdit.record.revision).toBe(2);

    // Next, Phone makes a newer offline edit (corrected time 28_000 > 20_000) while still stale on baseRevision=1
    const newerPhoneEdit = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({
        pageNumber: 3,
        offsetFraction: 0.1,
        baseRevision: 1,
        editedAt: 28_000,
      }),
      30_000,
      30_000,
    );

    expect(newerPhoneEdit.status).toBe("conflict_client_won");
    expect(newerPhoneEdit.record.revision).toBe(3);
    expect(newerPhoneEdit.record.pageNumber).toBe(3);
    expect(newerPhoneEdit.record.offsetFraction).toBeCloseTo(0.1);

    const logCount = await env.DB.prepare("SELECT COUNT(*) as cnt FROM conflict_log").first<{ cnt: number }>();
    expect(logCount?.cnt).toBe(2);
    const recoveredLoser = await env.DB.prepare(
      "SELECT loser_page_number, loser_offset_fraction, loser_device_id FROM conflict_log ORDER BY id DESC LIMIT 1",
    ).first<{ loser_page_number: number; loser_offset_fraction: number; loser_device_id: string }>();
    expect(recoveredLoser?.loser_page_number).toBe(12);
    expect(recoveredLoser?.loser_offset_fraction).toBeCloseTo(0.75);
    expect(recoveredLoser?.loser_device_id).toBe(PC_DEVICE.deviceId);
  });

  it("keeps pageNumber and offsetFraction atomic and never picks highest page blindly", async () => {
    const env = makeTestEnv();
    await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ pageNumber: 10, offsetFraction: 0.1, baseRevision: 0, editedAt: 10_000 }),
      10_000,
      10_000,
    );

    // Phone later jumped BACK to page 4, 0.9 with a newer timestamp
    const res = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({ pageNumber: 4, offsetFraction: 0.9, baseRevision: 0, editedAt: 15_000 }),
      15_000,
      15_000,
    );

    expect(res.status).toBe("conflict_client_won");
    expect(res.record.pageNumber).toBe(4);
    expect(res.record.offsetFraction).toBeCloseTo(0.9);
  });

  it("allows marking an already-read chapter unread again if that edit is newer", async () => {
    const env = makeTestEnv();
    await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ read: true, pageNumber: 25, offsetFraction: 1, baseRevision: 0, editedAt: 10_000 }),
      10_000,
      10_000,
    );

    // Even with stale baseRevision=0, a newer mark-unread edit wins
    const unreadRes = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({ read: false, pageNumber: 0, offsetFraction: 0, baseRevision: 0, editedAt: 20_000 }),
      20_000,
      20_000,
    );

    expect(unreadRes.status).toBe("conflict_client_won");
    expect(unreadRes.record.read).toBe(false);
    expect(unreadRes.record.pageNumber).toBe(0);
  });

  it("prevents untouched/empty first-sync progress from overwriting existing progress", async () => {
    const env = makeTestEnv();
    await applyProgressChange(
      env,
      PC_DEVICE,
      makeChange({ read: true, bookmark: true, pageNumber: 14, offsetFraction: 0.6, editedAt: 50_000 }),
      50_000,
      50_000,
    );

    // Phone performs first sync with an untouched chapter (even if clock clientNow is newer!)
    const firstSyncEmpty = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({
        read: false,
        bookmark: false,
        pageNumber: 0,
        offsetFraction: 0,
        baseRevision: 0,
        editedAt: 0,
        isFirstSync: true,
      }),
      90_000,
      90_000,
    );

    expect(firstSyncEmpty.status).toBe("ignored_empty");
    expect(firstSyncEmpty.record.read).toBe(true);
    expect(firstSyncEmpty.record.bookmark).toBe(true);
    expect(firstSyncEmpty.record.pageNumber).toBe(14);
    expect(firstSyncEmpty.record.offsetFraction).toBeCloseTo(0.6);

    // Pre-sync non-empty progress (editedAt = 0) also must NOT overwrite timestamped progress on conflict
    const firstSyncPreSyncNonEmpty = await applyProgressChange(
      env,
      PHONE_DEVICE,
      makeChange({
        read: false,
        pageNumber: 3,
        offsetFraction: 0.2,
        baseRevision: 0,
        editedAt: 0,
        isFirstSync: true,
      }),
      95_000,
      95_000,
    );
    expect(firstSyncPreSyncNonEmpty.status).toBe("conflict_server_won");
    expect(firstSyncPreSyncNonEmpty.record.pageNumber).toBe(14);
  });
});

describe("Worker HTTP endpoints (/sync/push & /sync/pull)", () => {
  it("authenticates hashed bearer keys and moves progress both ways between PC and Phone", async () => {
    const env = makeTestEnv();
    const pcToken = "pc-secret-token-0123456789abcdef";
    const phoneToken = "phone-secret-token-0123456789abcd";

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

    // Unauthenticated request -> 401
    const unauth = await worker.fetch(new Request("https://sync.test/sync/pull"), env);
    expect(unauth.status).toBe(401);

    // PC pushes chapter progress
    const pushReq = new Request("https://sync.test/sync/push", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${pcToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        clientNow: Date.now(),
        changes: [
          makeChange({
            read: false,
            bookmark: true,
            pageNumber: 7,
            offsetFraction: 0.55,
            editedAt: Date.now(),
          }),
        ],
      }),
    });
    const pushRes = await worker.fetch(pushReq, env);
    expect(pushRes.status).toBe(200);
    const pushJson = (await pushRes.json()) as PushResponseBody;
    expect(pushJson.results[0].status).toBe("accepted");
    expect(pushJson.results[0].record.revision).toBe(1);

    // Phone pulls changes after_seq=0
    const pullReq = new Request("https://sync.test/sync/pull?after_seq=0&limit=50", {
      headers: { Authorization: `Bearer ${phoneToken}` },
    });
    const pullRes = await worker.fetch(pullReq, env);
    expect(pullRes.status).toBe(200);
    const pullJson = (await pullRes.json()) as PullResponseBody;
    expect(pullJson.latestSeq).toBe(1);
    expect(pullJson.changes).toHaveLength(1);
    expect(pullJson.changes[0].pageNumber).toBe(7);
    expect(pullJson.changes[0].offsetFraction).toBeCloseTo(0.55);
    expect(pullJson.changes[0].bookmark).toBe(true);
  });
});
