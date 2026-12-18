import type { AuthenticatedDevice, Env } from "./types";

/**
 * Hashes a raw device secret token with SHA-256 (lowercase hex) so the server
 * never stores plaintext bearer keys.
 */
export async function sha256Hex(rawToken: string): Promise<string> {
  const bytes = new TextEncoder().encode(rawToken);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

/**
 * Validates the `Authorization: Bearer <token>` header against active rows in `devices`.
 */
export async function authenticateRequest(
  request: Request,
  env: Env,
): Promise<AuthenticatedDevice | null> {
  const authHeader = request.headers.get("Authorization");
  if (!authHeader || !authHeader.startsWith("Bearer ")) {
    return null;
  }
  const token = authHeader.slice("Bearer ".length).trim();
  if (token.length < 16) {
    return null;
  }

  const keyHash = await sha256Hex(token);
  const row = await env.DB.prepare(
    "SELECT device_id, name FROM devices WHERE key_hash = ? AND revoked_at IS NULL LIMIT 1",
  )
    .bind(keyHash)
    .first<{ device_id: string; name: string }>();

  if (!row) {
    return null;
  }
  return { deviceId: row.device_id, name: row.name };
}
