import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";

/**
 * Lightweight D1Database test double backed by Node 26's built-in `node:sqlite`.
 * Lets Vitest run real SQLite queries (`ON CONFLICT`, `WHERE`, `RETURNING`) locally.
 */
export function createTestD1Database(): D1Database {
  const sqlite = new DatabaseSync(":memory:");
  const schemaPath = resolve(__dirname, "../schema.sql");
  sqlite.exec(readFileSync(schemaPath, "utf8"));

  function makePrepared(sql: string, boundParams: unknown[] = []): D1PreparedStatement {
    const stmt: D1PreparedStatement = {
      bind(...values: unknown[]): D1PreparedStatement {
        return makePrepared(sql, values);
      },
      async first<T = Record<string, unknown>>(colName?: string): Promise<T | null> {
        const prepared = sqlite.prepare(sql);
        const row = prepared.get(...(boundParams as never[])) as Record<string, unknown> | undefined;
        if (!row) return null;
        if (colName) {
          return (row[colName] ?? null) as T | null;
        }
        return { ...row } as T;
      },
      async run<T = Record<string, unknown>>(): Promise<D1Result<T>> {
        const prepared = sqlite.prepare(sql);
        if (/\bRETURNING\b/i.test(sql)) {
          const rows = prepared.all(...(boundParams as never[])) as Record<string, unknown>[];
          return {
            results: rows.map((r) => ({ ...r })) as T[],
            success: true,
            meta: {
              duration: 0,
              size_after: 0,
              rows_read: rows.length,
              rows_written: rows.length,
              last_row_id: 0,
              changed_db: rows.length > 0,
              changes: rows.length,
            },
          };
        }
        const info = prepared.run(...(boundParams as never[]));
        return {
          results: [] as T[],
          success: true,
          meta: {
            duration: 0,
            size_after: 0,
            rows_read: 0,
            rows_written: Number(info.changes ?? 0),
            last_row_id: Number(info.lastInsertRowid ?? 0),
            changed_db: Number(info.changes ?? 0) > 0,
            changes: Number(info.changes ?? 0),
          },
        };
      },
      async all<T = Record<string, unknown>>(): Promise<D1Result<T>> {
        const prepared = sqlite.prepare(sql);
        const rows = prepared.all(...(boundParams as never[])) as Record<string, unknown>[];
        return {
          results: rows.map((r) => ({ ...r })) as T[],
          success: true,
          meta: {
            duration: 0,
            size_after: 0,
            rows_read: rows.length,
            rows_written: 0,
            last_row_id: 0,
            changed_db: false,
            changes: 0,
          },
        };
      },
      async raw(): Promise<never> {
        throw new Error("raw() not implemented in test shim");
      },
    } as unknown as D1PreparedStatement;
    return stmt;
  }

  return {
    prepare(query: string): D1PreparedStatement {
      return makePrepared(query);
    },
    async batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]> {
      sqlite.exec("BEGIN IMMEDIATE");
      try {
        const results: D1Result<T>[] = [];
        for (const s of statements) {
          results.push(await s.run<T>());
        }
        sqlite.exec("COMMIT");
        return results;
      } catch (err) {
        sqlite.exec("ROLLBACK");
        throw err;
      }
    },
    async exec(query: string): Promise<D1ExecResult> {
      sqlite.exec(query);
      return { count: 1, duration: 0 };
    },
    withSession(): D1DatabaseSession {
      throw new Error("withSession() not implemented in test shim");
    },
    async dump(): Promise<ArrayBuffer> {
      return new ArrayBuffer(0);
    },
  } as unknown as D1Database;
}
