import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { getDb, ORIGINAL_DIR, THUMB_DIR } from '../db';
import { getBackupSettings, markBackupAttempt, recordBackupOutcome } from './config';
import { archivePath, writeTarGz } from './tar';
import type { TarEntry } from './tar';
import { deleteFile, ensureRemoteDir, listFiles, putFile } from './webdav';
import type { WebDavConfig } from './webdav';

/** 单份备份内存/流量上限；超过说明图片归档该瘦身了。 */
const MAX_ARCHIVE_BYTES = 300 * 1024 * 1024;
const FILE_PREFIX = 'promptvault-';
const FILE_RE = /^promptvault-\d{8}-\d{6}\.tar\.gz$/;

export interface BackupRunResult {
  file: string;
  size: number;
  durationMs: number;
  removed: number;
}

export interface ZonedParts {
  dateKey: string;
  hour: number;
  minute: number;
  second: number;
}

/** 按指定时区拆出日期与时分，容器 TZ=UTC 时也能对上配置的本地时刻。 */
export function zonedParts(date: Date, timezone: string): ZonedParts {
  const fmt = new Intl.DateTimeFormat('en-CA', {
    timeZone: timezone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23',
  });
  const map: Record<string, string> = {};
  for (const part of fmt.formatToParts(date)) {
    if (part.type !== 'literal') map[part.type] = part.value;
  }
  const hour = Number(map.hour === '24' ? '0' : map.hour);
  const month = map.month || '01';
  const day = map.day || '01';
  return {
    dateKey: `${map.year}-${month}-${day}`,
    hour,
    minute: Number(map.minute || '0'),
    second: Number(map.second || '0'),
  };
}

function formatStamp(date: Date, timezone: string): string {
  const p = zonedParts(date, timezone);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${p.dateKey.replace(/-/g, '')}-${pad(p.hour)}${pad(p.minute)}${pad(p.second)}`;
}

async function snapshotDatabase(dest: string): Promise<void> {
  const db = getDb();
  await db.backup(dest);
}

async function sha256File(file: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const hash = crypto.createHash('sha256');
    const stream = fs.createReadStream(file);
    stream.on('data', (chunk) => hash.update(chunk));
    stream.on('error', reject);
    stream.on('end', () => resolve(hash.digest('hex')));
  });
}

async function collectUploads(): Promise<TarEntry[]> {
  const entries: TarEntry[] = [];
  const dirs: [string, string][] = [
    [ORIGINAL_DIR, 'uploads/original'],
    [THUMB_DIR, 'uploads/thumb'],
  ];
  for (const [dir, prefix] of dirs) {
    let names: string[] = [];
    try {
      names = await fs.promises.readdir(dir);
    } catch {
      continue;
    }
    for (const name of names) {
      if (name.startsWith('.')) continue;
      const full = path.join(dir, name);
      const stat = await fs.promises.stat(full).catch(() => null);
      if (!stat?.isFile()) continue;
      entries.push({
        name: archivePath(prefix, name),
        size: stat.size,
        mtime: stat.mtime,
        file: full,
      });
    }
  }
  entries.sort((a, b) => a.name.localeCompare(b.name));
  return entries;
}

function counts(): Record<string, number> {
  const db = getDb();
  const n = (sql: string) => (db.prepare(sql).get() as { n: number }).n;
  return {
    prompts: n('SELECT COUNT(*) AS n FROM prompts'),
    images: n('SELECT COUNT(*) AS n FROM prompt_images'),
    tags: n('SELECT COUNT(*) AS n FROM tags'),
    collections: n('SELECT COUNT(*) AS n FROM collections'),
  };
}

let running = false;
let runningSince = 0;

export function isBackupRunning(): boolean {
  if (!running) return false;
  // 超过 30 分钟视为卡死，允许下一次触发接管
  if (Date.now() - runningSince > 30 * 60 * 1000) {
    running = false;
    return false;
  }
  return true;
}

function webdavConfig(settings: {
  url: string;
  username: string;
  password: string;
  remoteDir: string;
}): WebDavConfig {
  if (!settings.url.trim()) throw new Error('未配置 WebDAV 地址');
  if (!settings.username.trim()) throw new Error('未配置 WebDAV 账号');
  if (!settings.password) throw new Error('未配置 WebDAV 应用密码');
  return {
    url: settings.url,
    username: settings.username,
    password: settings.password,
    remoteDir: settings.remoteDir,
  };
}

/** 生成归档：数据库一致性快照 + 图片 + manifest。 */
export async function buildArchive(settings: {
  timezone: string;
}): Promise<{ file: string; filePath: string; size: number; tmpDir: string }> {
  const tmpDir = await fs.promises.mkdtemp(path.join(os.tmpdir(), 'pv-backup-'));
  const dbSnap = path.join(tmpDir, 'app.db');
  await snapshotDatabase(dbSnap);

  const uploads = await collectUploads();
  const dbStat = await fs.promises.stat(dbSnap);
  const createdAt = new Date();
  const manifest = {
    format: 1,
    app: 'PromptVault',
    createdAt: createdAt.toISOString(),
    timezone: settings.timezone,
    counts: counts(),
    uploads: uploads.length,
    dbSha256: await sha256File(dbSnap),
    dbBytes: dbStat.size,
    note: '解压到 DATA_DIR 即可恢复；不包含 .session-secret，恢复后需重新登录。',
  };

  const manifestBuf = Buffer.from(JSON.stringify(manifest, null, 2), 'utf8');
  const entries: TarEntry[] = [
    { name: 'app.db', size: dbStat.size, mtime: dbStat.mtime, file: dbSnap },
    ...uploads,
    {
      name: 'manifest.json',
      size: manifestBuf.length,
      mtime: createdAt,
      content: manifestBuf,
    },
  ];

  const file = `${FILE_PREFIX}${formatStamp(createdAt, settings.timezone)}.tar.gz`;
  const archive = path.join(tmpDir, file);
  const size = await writeTarGz(archive, entries);
  return { file, filePath: archive, size, tmpDir };
}

async function pruneRemote(config: WebDavConfig, keep: number): Promise<number> {
  const files = await listFiles(config);
  const ours = files
    .filter((f) => FILE_RE.test(f.name))
    .sort((a, b) => (a.name < b.name ? 1 : a.name > b.name ? -1 : 0));
  let removed = 0;
  for (const file of ours.slice(keep)) {
    await deleteFile(config, file.name);
    removed += 1;
  }
  return removed;
}

export async function runBackup(options: { trigger: 'manual' | 'scheduled' }): Promise<BackupRunResult> {
  if (isBackupRunning()) throw new Error('已有备份任务在进行中');
  running = true;
  runningSince = Date.now();
  const startedAt = Date.now();
  const at = new Date().toISOString();

  let tmpDir: string | null = null;
  try {
    const settings = getBackupSettings();
    markBackupAttempt(at, zonedParts(new Date(), settings.timezone).dateKey);
    const config = webdavConfig(settings);

    const built = await buildArchive({ timezone: settings.timezone });
    tmpDir = built.tmpDir;

    if (built.size > MAX_ARCHIVE_BYTES) {
      throw new Error(
        `备份体积 ${(built.size / 1024 / 1024).toFixed(1)} MB 超过上限 ${MAX_ARCHIVE_BYTES / 1024 / 1024} MB`,
      );
    }

    await ensureRemoteDir(config);
    await putFile(config, built.file, built.filePath, built.size);
    const removed = await pruneRemote(config, Math.max(1, Math.min(30, settings.keep)));

    const durationMs = Date.now() - startedAt;
    recordBackupOutcome({
      at,
      status: 'success',
      file: built.file,
      size: built.size,
      durationMs,
      error: null,
    });
    console.log(`[BACKUP] ${options.trigger} ok: ${built.file} ${built.size}B in ${durationMs}ms, pruned ${removed}`);
    return { file: built.file, size: built.size, durationMs, removed };
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    recordBackupOutcome({
      at,
      status: 'failed',
      durationMs: Date.now() - startedAt,
      error: message,
    });
    console.error(`[BACKUP] ${options.trigger} failed:`, message);
    throw err;
  } finally {
    running = false;
    if (tmpDir) await fs.promises.rm(tmpDir, { recursive: true, force: true }).catch(() => {});
  }
}
