import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import Database from 'better-sqlite3';
import bcrypt from 'bcryptjs';

export const DATA_DIR = process.env.DATA_DIR || '/data';
export const UPLOADS_DIR = path.join(DATA_DIR, 'uploads');
export const ORIGINAL_DIR = path.join(UPLOADS_DIR, 'original');
export const THUMB_DIR = path.join(UPLOADS_DIR, 'thumb');
export const DB_PATH = path.join(DATA_DIR, 'app.db');

const SCHEMA = `
CREATE TABLE IF NOT EXISTS users (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  username TEXT UNIQUE NOT NULL,
  password_hash TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS collections (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  slug TEXT UNIQUE NOT NULL,
  description TEXT,
  cover_path TEXT,
  cover_thumb_path TEXT,
  is_public INTEGER NOT NULL DEFAULT 1,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS prompts (
  id INTEGER PRIMARY KEY,
  title TEXT NOT NULL,
  type TEXT NOT NULL CHECK(type IN ('text2img','img2img')),
  positive_prompt TEXT NOT NULL,
  negative_prompt TEXT,
  model TEXT,
  sampler TEXT,
  steps INTEGER,
  cfg_scale REAL,
  seed TEXT,
  width INTEGER,
  height INTEGER,
  lora TEXT,
  source_url TEXT,
  notes TEXT,
  visibility TEXT NOT NULL DEFAULT 'public' CHECK(visibility IN ('public','private')),
  status TEXT NOT NULL DEFAULT 'published',
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS prompt_images (
  id INTEGER PRIMARY KEY,
  prompt_id INTEGER NOT NULL REFERENCES prompts(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK(role IN ('example','reference','generated')),
  file_path TEXT NOT NULL,
  thumb_path TEXT NOT NULL,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS tags (
  id INTEGER PRIMARY KEY,
  name TEXT UNIQUE NOT NULL
);
CREATE TABLE IF NOT EXISTS prompt_tags (
  prompt_id INTEGER NOT NULL REFERENCES prompts(id) ON DELETE CASCADE,
  tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
  PRIMARY KEY(prompt_id, tag_id)
);
CREATE TABLE IF NOT EXISTS collection_prompts (
  collection_id INTEGER NOT NULL REFERENCES collections(id) ON DELETE CASCADE,
  prompt_id INTEGER NOT NULL REFERENCES prompts(id) ON DELETE CASCADE,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  PRIMARY KEY(collection_id, prompt_id)
);
CREATE TABLE IF NOT EXISTS site_settings (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE VIRTUAL TABLE IF NOT EXISTS prompt_search USING fts5(
  title, positive_prompt, negative_prompt, tags, tokenize = 'trigram'
);
CREATE INDEX IF NOT EXISTS idx_prompt_images_prompt ON prompt_images(prompt_id);
CREATE INDEX IF NOT EXISTS idx_collection_prompts_col ON collection_prompts(collection_id);
CREATE INDEX IF NOT EXISTS idx_prompts_visibility ON prompts(visibility, status);
CREATE INDEX IF NOT EXISTS idx_prompts_public_feed
  ON prompts(visibility, status, updated_at DESC, id DESC);
`;

function ensureDirs() {
  for (const dir of [DATA_DIR, UPLOADS_DIR, ORIGINAL_DIR, THUMB_DIR]) {
    fs.mkdirSync(dir, { recursive: true });
  }
}

function initialPasswordPath(): string {
  return path.join(DATA_DIR, '.initial-admin-password');
}

/** Remove the first-run password file after the admin changes the password. */
export function clearInitialPasswordFile(): void {
  try {
    fs.unlinkSync(initialPasswordPath());
  } catch {
    /* not present */
  }
}

function initAdmin(db: Database.Database) {
  const row = db.prepare('SELECT COUNT(*) AS n FROM users').get() as { n: number };
  if (row.n > 0) return;
  const username = process.env.ADMIN_USERNAME || 'admin';
  const envPassword = process.env.ADMIN_PASSWORD || '';
  let password: string;
  let writtenToFile = false;
  if (envPassword.length >= 8) {
    password = envPassword;
  } else {
    if (envPassword) console.warn('[INIT] ADMIN_PASSWORD 少于 8 位，已忽略并改用随机初始密码');
    password = crypto.randomBytes(9).toString('base64url').slice(0, 12);
    writtenToFile = true;
  }
  const hash = bcrypt.hashSync(password, 12);
  db.prepare('INSERT INTO users (username, password_hash, created_at) VALUES (?, ?, ?)').run(
    username,
    hash,
    new Date().toISOString(),
  );
  // 安全要求：首次初始密码只在 0600 文件或由 ADMIN_PASSWORD 提供，绝不打印到日志。
  if (writtenToFile) {
    const file = initialPasswordPath();
    fs.writeFileSync(file, `${password}\n`, { mode: 0o600 });
    try { fs.chmodSync(file, 0o600); } catch { /* best effort */ }
  } else {
    // 用环境变量初始化时清掉可能残留的旧密码文件，避免误导。
    clearInitialPasswordFile();
  }
  console.log(`[INIT] Admin username: ${username}`);
  if (writtenToFile) {
    console.log(`[INIT] 初始密码已写入 ${initialPasswordPath()}（仅本次初始化生成，请登录后立即修改密码）`);
  } else {
    console.log('[INIT] 管理员已使用环境变量 ADMIN_PASSWORD 初始化，请登录后立即修改密码');
  }
}

function initSearchIndex(db: Database.Database) {
  const counts = db
    .prepare('SELECT (SELECT COUNT(*) FROM prompts) AS prompts, (SELECT COUNT(*) FROM prompt_search) AS indexed')
    .get() as { prompts: number; indexed: number };
  if (counts.prompts === counts.indexed) return;

  const insert = db.prepare(`
    INSERT INTO prompt_search(rowid, title, positive_prompt, negative_prompt, tags)
    SELECT p.id, p.title, p.positive_prompt, COALESCE(p.negative_prompt, ''),
      COALESCE((
        SELECT group_concat(t.name, ' ')
        FROM prompt_tags pt JOIN tags t ON t.id = pt.tag_id
        WHERE pt.prompt_id = p.id
      ), '')
    FROM prompts p
  `);
  db.transaction(() => {
    db.prepare('DELETE FROM prompt_search').run();
    insert.run();
  })();
}

function initDb(): Database.Database {
  ensureDirs();
  const db = new Database(DB_PATH);
  db.pragma('journal_mode = WAL');
  db.pragma('foreign_keys = ON');
  db.pragma('busy_timeout = 5000');
  db.exec(SCHEMA);
  initSearchIndex(db);
  initAdmin(db);
  return db;
}

const globalForDb = globalThis as unknown as { __pvDb?: Database.Database };

export function getDb(): Database.Database {
  if (!globalForDb.__pvDb) globalForDb.__pvDb = initDb();
  return globalForDb.__pvDb;
}

export function getSessionSecret(): Uint8Array {
  const file = path.join(DATA_DIR, '.session-secret');
  ensureDirs();
  try {
    const hex = fs.readFileSync(file, 'utf8').trim();
    if (hex.length >= 64) return Buffer.from(hex, 'hex');
  } catch {
    /* generate below */
  }
  const hex = crypto.randomBytes(32).toString('hex');
  fs.writeFileSync(file, hex, { mode: 0o600 });
  return Buffer.from(hex, 'hex');
}

export function nowIso(): string {
  return new Date().toISOString();
}
