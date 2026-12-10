import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { getDb, nowIso, DATA_DIR } from '../db';

/**
 * 备份配置持久化。
 * 存在 site_settings 的 `backup` 键里；WebDAV 密码用 AES-256-GCM 加密，
 * 密钥单独放在 DATA_DIR/.backup-key（0600），不随备份上传。
 */

const SETTINGS_KEY = 'backup';
const KEY_FILE = path.join(DATA_DIR, '.backup-key');
const SECRET_PREFIX = 'v1.';

export const DEFAULT_WEBDAV_URL = 'https://dav.jianguoyun.com/dav/';

export interface BackupSettings {
  enabled: boolean;
  url: string;
  username: string;
  /** 解密后的密码，不落日志、不回前端 */
  password: string;
  remoteDir: string;
  hour: number;
  minute: number;
  timezone: string;
  keep: number;
  lastRunAt: string | null;
  lastSuccessAt: string | null;
  lastAttemptAt: string | null;
  attemptsToday: number;
  attemptDateKey: string | null;
  lastStatus: 'never' | 'success' | 'failed';
  lastError: string | null;
  lastFile: string | null;
  lastSize: number | null;
  lastDurationMs: number | null;
}

export interface BackupPublicSettings extends Omit<BackupSettings, 'password'> {
  hasPassword: boolean;
  provider: 'jianguoyun' | 'custom';
}

const DEFAULTS: BackupSettings = {
  enabled: false,
  url: DEFAULT_WEBDAV_URL,
  username: '',
  password: '',
  remoteDir: 'promptvault',
  hour: 3,
  minute: 30,
  timezone: 'Asia/Shanghai',
  keep: 7,
  lastRunAt: null,
  lastSuccessAt: null,
  lastAttemptAt: null,
  attemptsToday: 0,
  attemptDateKey: null,
  lastStatus: 'never',
  lastError: null,
  lastFile: null,
  lastSize: null,
  lastDurationMs: null,
};

function ensureKey(): Buffer {
  try {
    const hex = fs.readFileSync(KEY_FILE, 'utf8').trim();
    if (hex.length >= 64) return Buffer.from(hex.slice(0, 64), 'hex');
  } catch {
    /* create below */
  }
  fs.mkdirSync(DATA_DIR, { recursive: true });
  const buf = crypto.randomBytes(32);
  fs.writeFileSync(KEY_FILE, buf.toString('hex'), { mode: 0o600 });
  return buf;
}

export function encryptSecret(plain: string): string {
  if (!plain) return '';
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', ensureKey(), iv);
  const enc = Buffer.concat([cipher.update(plain, 'utf8'), cipher.final()]);
  const tag = cipher.getAuthTag();
  return SECRET_PREFIX + Buffer.concat([iv, tag, enc]).toString('base64url');
}

export function decryptSecret(payload: string): string {
  if (!payload) return '';
  if (!payload.startsWith(SECRET_PREFIX)) return '';
  try {
    const raw = Buffer.from(payload.slice(SECRET_PREFIX.length), 'base64url');
    const iv = raw.subarray(0, 12);
    const tag = raw.subarray(12, 28);
    const enc = raw.subarray(28);
    const decipher = crypto.createDecipheriv('aes-256-gcm', ensureKey(), iv);
    decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(enc), decipher.final()]).toString('utf8');
  } catch {
    return '';
  }
}

function readRaw(): Record<string, unknown> {
  const row = getDb().prepare('SELECT value FROM site_settings WHERE key = ?').get(SETTINGS_KEY) as
    | { value: string }
    | undefined;
  if (!row?.value) return {};
  try {
    const parsed = JSON.parse(row.value);
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

function writeRaw(value: Record<string, unknown>): void {
  getDb()
    .prepare(
      `INSERT INTO site_settings (key, value, updated_at) VALUES (?, ?, ?)
       ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
    )
    .run(SETTINGS_KEY, JSON.stringify(value), nowIso());
}

function str(value: unknown, fallback: string): string {
  return typeof value === 'string' ? value : fallback;
}

function num(value: unknown, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

export function getBackupSettings(): BackupSettings {
  const raw = readRaw();
  const status = str(raw.lastStatus, 'never');
  return {
    enabled: raw.enabled === true,
    url: str(raw.url, DEFAULTS.url),
    username: str(raw.username, ''),
    password: decryptSecret(str(raw.passwordEnc, '')),
    remoteDir: str(raw.remoteDir, DEFAULTS.remoteDir),
    hour: num(raw.hour, DEFAULTS.hour),
    minute: num(raw.minute, DEFAULTS.minute),
    timezone: str(raw.timezone, DEFAULTS.timezone),
    keep: num(raw.keep, DEFAULTS.keep),
    lastRunAt: typeof raw.lastRunAt === 'string' ? raw.lastRunAt : null,
    lastSuccessAt: typeof raw.lastSuccessAt === 'string' ? raw.lastSuccessAt : null,
    lastAttemptAt: typeof raw.lastAttemptAt === 'string' ? raw.lastAttemptAt : null,
    attemptsToday: num(raw.attemptsToday, 0),
    attemptDateKey: typeof raw.attemptDateKey === 'string' ? raw.attemptDateKey : null,
    lastStatus: status === 'success' || status === 'failed' ? status : 'never',
    lastError: typeof raw.lastError === 'string' ? raw.lastError : null,
    lastFile: typeof raw.lastFile === 'string' ? raw.lastFile : null,
    lastSize: typeof raw.lastSize === 'number' ? raw.lastSize : null,
    lastDurationMs: typeof raw.lastDurationMs === 'number' ? raw.lastDurationMs : null,
  };
}

export function getBackupPublicSettings(): BackupPublicSettings {
  const s = getBackupSettings();
  const { password, ...rest } = s;
  return {
    ...rest,
    hasPassword: Boolean(password),
    provider: s.url.includes('jianguoyun.com') ? 'jianguoyun' : 'custom',
  };
}

export interface BackupSettingsPatch {
  enabled?: boolean;
  url?: string;
  username?: string;
  /** 不传或空字符串表示保持原密码 */
  password?: string;
  remoteDir?: string;
  hour?: number;
  minute?: number;
  timezone?: string;
  keep?: number;
}

export function updateBackupSettings(patch: BackupSettingsPatch): BackupPublicSettings {
  const raw = readRaw();
  const next: Record<string, unknown> = { ...raw };

  if (typeof patch.enabled === 'boolean') next.enabled = patch.enabled;
  if (typeof patch.url === 'string') next.url = patch.url.trim();
  if (typeof patch.username === 'string') next.username = patch.username.trim();
  if (typeof patch.remoteDir === 'string') {
    next.remoteDir = patch.remoteDir.trim().replace(/^\/+|\/+$/g, '');
  }
  if (typeof patch.hour === 'number') next.hour = patch.hour;
  if (typeof patch.minute === 'number') next.minute = patch.minute;
  if (typeof patch.timezone === 'string' && patch.timezone.trim()) next.timezone = patch.timezone.trim();
  if (typeof patch.keep === 'number') next.keep = patch.keep;
  if (typeof patch.password === 'string' && patch.password.length > 0) {
    next.passwordEnc = encryptSecret(patch.password);
  }

  next.updatedAt = nowIso();
  writeRaw(next);
  return getBackupPublicSettings();
}

export interface BackupOutcome {
  at: string;
  status: 'success' | 'failed';
  file?: string | null;
  size?: number | null;
  durationMs: number;
  error?: string | null;
}

export function markBackupAttempt(at = nowIso(), dateKey?: string): void {
  const raw = readRaw();
  raw.lastAttemptAt = at;
  if (dateKey) {
    const sameDay = raw.attemptDateKey === dateKey;
    raw.attemptDateKey = dateKey;
    raw.attemptsToday = (sameDay ? num(raw.attemptsToday, 0) : 0) + 1;
  }
  writeRaw(raw);
}

export function recordBackupOutcome(outcome: BackupOutcome): void {
  const raw = readRaw();
  raw.lastAttemptAt = outcome.at;
  raw.lastRunAt = outcome.at;
  if (outcome.status === 'success') raw.lastSuccessAt = outcome.at;
  raw.lastStatus = outcome.status;
  raw.lastError = outcome.error ? outcome.error.slice(0, 500) : null;
  raw.lastFile = outcome.status === 'success' ? outcome.file ?? null : raw.lastFile ?? null;
  raw.lastSize = outcome.status === 'success' ? outcome.size ?? null : raw.lastSize ?? null;
  raw.lastDurationMs = outcome.durationMs;
  writeRaw(raw);
}

/** 判断某个 IANA 时区是否可用，顺便给前端做校验。 */
export function isValidTimezone(tz: string): boolean {
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: tz }).format(new Date());
    return true;
  } catch {
    return false;
  }
}
