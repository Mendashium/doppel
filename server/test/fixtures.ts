import { createTestD1Database } from "./d1-shim";
import type { AuthenticatedDevice, Env, ProgressChangeInput } from "../src/types";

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
