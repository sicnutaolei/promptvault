import { getBackupSettings } from './config';
import { isBackupRunning, runBackup, zonedParts } from './service';

/**
 * 进程内每日调度：每 5 分钟检查一次是否到了配置的本地时刻。
 * 单容器部署足够；重启期间错过的当天备份，会在启动后第一次检查时补跑。
 */

const TICK_MS = 5 * 60 * 1000;
const MIN_RETRY_GAP_MS = 30 * 60 * 1000;

const globalForScheduler = globalThis as unknown as { __pvBackupScheduler?: boolean };

function shouldRunNow(now: Date): string | null {
  const settings = getBackupSettings();
  if (!settings.enabled) return null;
  if (!settings.url.trim() || !settings.username.trim() || !settings.password) return null;
  if (isBackupRunning()) return null;

  const parts = zonedParts(now, settings.timezone);
  const target = settings.hour * 60 + settings.minute;
  const current = parts.hour * 60 + parts.minute;
  if (current < target) return null;

  if (settings.lastSuccessAt) {
    const last = zonedParts(new Date(settings.lastSuccessAt), settings.timezone);
    if (last.dateKey === parts.dateKey) return null;
  }
  // 当天连续失败最多尝试 3 次，避免配置错误时每半小时打一次远程
  if (settings.attemptDateKey === parts.dateKey && settings.attemptsToday >= 3) return null;
  if (settings.lastAttemptAt) {
    const gap = now.getTime() - new Date(settings.lastAttemptAt).getTime();
    if (gap >= 0 && gap < MIN_RETRY_GAP_MS) return null;
  }
  return parts.dateKey;
}

async function tick(): Promise<void> {
  try {
    const due = shouldRunNow(new Date());
    if (!due) return;
    console.log(`[BACKUP] 定时备份触发（${due}）`);
    const result = await runBackup({ trigger: 'scheduled' });
    console.log(`[BACKUP] 定时备份完成：${result.file}，${result.size} 字节，清理旧备份 ${result.removed} 份`);
  } catch (err) {
    console.error('[BACKUP] 定时备份失败：', err instanceof Error ? err.message : err);
  }
}

export function startBackupScheduler(): void {
  if (globalForScheduler.__pvBackupScheduler) return;
  globalForScheduler.__pvBackupScheduler = true;

  const first = setTimeout(() => void tick(), 20_000);
  first.unref?.();
  const timer = setInterval(() => void tick(), TICK_MS);
  timer.unref?.();
  console.log('[BACKUP] 调度器已启动（每 5 分钟检查一次）');
}
