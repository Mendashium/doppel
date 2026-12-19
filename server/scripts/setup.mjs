#!/usr/bin/env node
import { execFileSync, spawnSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { createRequire } from "node:module";
import readline from "node:readline/promises";

const require = createRequire(import.meta.url);
const qrcode = require("qrcode-terminal");

const SERVER_DIR = resolve(import.meta.dirname, "..");
const TEMPLATE_TOML = join(SERVER_DIR, "wrangler.toml");
const LOCAL_TOML = join(SERVER_DIR, "wrangler.local.toml");
const DB_NAME = "yokai-sync-db";

const LOCAL_WRANGLER_BIN = join(SERVER_DIR, "node_modules", "wrangler", "bin", "wrangler.js");

function runWrangler(args, { allowFail = false, capture = true } = {}) {
  const result = existsSync(LOCAL_WRANGLER_BIN)
    ? spawnSync(process.execPath, [LOCAL_WRANGLER_BIN, ...args], {
        cwd: SERVER_DIR,
        encoding: "utf8",
        stdio: capture ? "pipe" : "inherit",
        shell: false,
      })
    : spawnSync(process.platform === "win32" ? "npx.cmd" : "npx", ["wrangler", ...args], {
        cwd: SERVER_DIR,
        encoding: "utf8",
        stdio: capture ? "pipe" : "inherit",
        shell: process.platform === "win32",
      });
  if (result.status !== 0 && !allowFail) {
    if (capture) {
      if (result.stdout) console.error(result.stdout);
      if (result.stderr) console.error(result.stderr);
    }
    throw new Error(`wrangler ${args.join(" ")} failed with code ${result.status}`);
  }
  return result;
}

function resolveOrCreateDatabaseId() {
  if (existsSync(LOCAL_TOML)) {
    const existing = readFileSync(LOCAL_TOML, "utf8");
    const match = existing.match(/database_id\s*=\s*"([0-9a-f-]{36})"/i);
    if (match && match[1] !== "00000000-0000-0000-0000-000000000000") {
      console.log(`Using existing database_id from wrangler.local.toml: ${match[1]}`);
      return match[1];
    }
  }

  console.log(`Checking existing D1 databases for '${DB_NAME}'...`);
  const listRes = runWrangler(["d1", "list", "--json"], { allowFail: true });
  if (listRes.status === 0 && listRes.stdout) {
    try {
      const dbs = JSON.parse(listRes.stdout);
      const found = dbs.find((d) => d.name === DB_NAME);
      if (found?.uuid) {
        console.log(`Found existing D1 database '${DB_NAME}' (${found.uuid}).`);
        return found.uuid;
      }
    } catch {
      // Fall through to create
    }
  }

  console.log(`Creating D1 database '${DB_NAME}'...`);
  const createRes = runWrangler(["d1", "create", DB_NAME]);
  const out = `${createRes.stdout ?? ""}\n${createRes.stderr ?? ""}`;
  const uuidMatch = out.match(/database_id\s*=\s*"([0-9a-f-]{36})"/i);
  if (!uuidMatch) {
    throw new Error(`Could not extract database_id from wrangler output:\n${out}`);
  }
  return uuidMatch[1];
}

function writeLocalWranglerConfig(databaseId) {
  const template = readFileSync(TEMPLATE_TOML, "utf8");
  const updated = template.replace(
    /database_id\s*=\s*"[0-9a-f-]{36}"/i,
    `database_id = "${databaseId}"`,
  );
  writeFileSync(LOCAL_TOML, updated, "utf8");
  console.log(`Wrote gitignored config: ${LOCAL_TOML}`);
}

function createDeviceRecord(label) {
  const deviceId = `dev_${randomBytes(8).toString("hex")}`;
  const token = randomBytes(32).toString("base64url");
  const keyHash = createHash("sha256").update(token, "utf8").digest("hex");
  const sql = `INSERT INTO devices (device_id, name, key_hash, created_at) VALUES ('${deviceId}', '${label.replace(/'/g, "''")}', '${keyHash}', ${Date.now()});\n`;
  const tempSqlFile = join(tmpdir(), `doppel-device-${deviceId}.sql`);
  writeFileSync(tempSqlFile, sql, "utf8");
  try {
    runWrangler(["d1", "execute", DB_NAME, "--remote", "--yes", "--config", LOCAL_TOML, "--file", tempSqlFile]);
  } finally {
    rmSync(tempSqlFile, { force: true });
  }
  return { deviceId, label, token };
}

function desktopConfigPath() {
  if (process.platform === "win32" && process.env.APPDATA) {
    return join(process.env.APPDATA, "Doppel", "sync-config.json");
  }
  return join(homedir(), ".config", "doppel", "sync-config.json");
}

async function main() {
  console.log("=== Doppel Sync One-Command Cloudflare Setup ===");

  const whoami = runWrangler(["whoami"], { allowFail: true });
  if (whoami.status !== 0) {
    console.log("You are not logged in to Wrangler. Launching `wrangler login`...");
    runWrangler(["login"], { capture: false });
  }

  const databaseId = resolveOrCreateDatabaseId();
  writeLocalWranglerConfig(databaseId);

  console.log("Applying D1 schema (--remote)...");
  runWrangler(["d1", "execute", DB_NAME, "--remote", "--yes", "--config", LOCAL_TOML, "--file=./schema.sql"], {
    capture: false,
  });

  console.log("Deploying Cloudflare Worker...");
  const deployRes = runWrangler(["deploy", "--config", LOCAL_TOML]);
  const deployOut = `${deployRes.stdout ?? ""}\n${deployRes.stderr ?? ""}`;
  console.log(deployOut);
  const urlMatch = deployOut.match(/https:\/\/[a-z0-9.-]+\.workers\.dev/i);
  if (!urlMatch) {
    throw new Error("Worker deployed, but could not parse *.workers.dev URL from output.");
  }
  const workerUrl = urlMatch[0].trim();

  console.log("\nRegistering two fresh device keys (PC + Phone) in remote D1...");
  const pcDevice = createDeviceRecord("Windows PC");
  const phoneDevice = createDeviceRecord("Android Phone");

  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  const writeDesktop = (
    await rl.question(`\nSave Windows PC sync key to ${desktopConfigPath()} automatically? (Y/n): `)
  )
    .trim()
    .toLowerCase();
  rl.close();

  if (writeDesktop === "" || writeDesktop === "y" || writeDesktop === "yes") {
    const cfgFile = desktopConfigPath();
    mkdirSync(resolve(cfgFile, ".."), { recursive: true });
    writeFileSync(
      cfgFile,
      JSON.stringify(
        {
          serverUrl: workerUrl,
          bearerToken: pcDevice.token,
          enabled: true,
        },
        null,
        2,
      ),
      "utf8",
    );
    console.log(`Saved Windows sync config to: ${cfgFile}`);
  } else {
    console.log(`\nWindows PC Sync Config -> URL: ${workerUrl} | Key: ${pcDevice.token}`);
  }

  const androidQrPayload = JSON.stringify({
    url: workerUrl,
    token: phoneDevice.token,
  });

  console.log("\n========================================================");
  console.log("Scan this QR code in Doppel Android -> Settings -> Progress & Library Sync:");
  console.log("========================================================\n");
  qrcode.generate(androidQrPayload, { small: true });
  console.log(`\nManual Android fallback -> URL: ${workerUrl}`);
  console.log(`Manual Android fallback -> Key: ${phoneDevice.token}`);
  console.log("\nKeep device keys private and never commit them to Git.");
}

main().catch((err) => {
  console.error("\nSetup failed:", err.message);
  process.exit(1);
});
