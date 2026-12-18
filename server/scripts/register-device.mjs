#!/usr/bin/env node
import { createHash, randomBytes } from "node:crypto";

const name = process.argv[2] ?? "my-device";
const deviceId = `dev_${randomBytes(8).toString("hex")}`;
const token = randomBytes(32).toString("base64url");
const keyHash = createHash("sha256").update(token, "utf8").digest("hex");
const createdAt = Date.now();

console.log("=== New Sync Device Credentials ===");
console.log("Device ID :", deviceId);
console.log("Device Name:", name);
console.log("Bearer Key (save ONLY inside your app private config, NEVER commit!):", token);
console.log("");
console.log("Run this SQL locally (or on --remote) to authorize this key hash:");
console.log(
  `INSERT INTO devices (device_id, name, key_hash, created_at) VALUES ('${deviceId}', '${name.replace(/'/g, "''")}', '${keyHash}', ${createdAt});`,
);
