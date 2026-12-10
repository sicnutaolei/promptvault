'use client';

import { useRouter } from 'next/navigation';
import { useState } from 'react';

export interface BackupSettingsView {
  enabled: boolean;
  url: string;
  username: string;
  hasPassword: boolean;
  remoteDir: string;
  hour: number;
  minute: number;
  timezone: string;
  keep: number;
  lastRunAt: string | null;
  lastAttemptAt: string | null;
  lastStatus: 'never' | 'success' | 'failed';
  lastError: string | null;
  lastFile: string | null;
  lastSize: number | null;
  lastDurationMs: number | null;
  provider: 'jianguoyun' | 'custom';
}

function formatBytes(bytes: number | null): string {
  if (!bytes) return '—';
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

function formatTime(iso: string | null): string {
  if (!iso) return '尚未运行';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString('zh-CN');
}

export default function BackupCard({ initial }: { initial: BackupSettingsView }) {
  const router = useRouter();
  const [form, setForm] = useState({
    enabled: initial.enabled,
    url: initial.url,
    username: initial.username,
    password: '',
    remoteDir: initial.remoteDir,
    hour: String(initial.hour),
    minute: String(initial.minute),
    timezone: initial.timezone,
    keep: String(initial.keep),
  });
  const [busy, setBusy] = useState<'' | 'save' | 'test' | 'run'>('');
  const [msg, setMsg] = useState('');
  const [err, setErr] = useState('');
  const [hasPassword, setHasPassword] = useState(initial.hasPassword);

  const set = (key: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) =>
    setForm((prev) => ({ ...prev, [key]: e.target.value }));

  function payload() {
    return {
      enabled: form.enabled,
      url: form.url.trim(),
      username: form.username.trim(),
      password: form.password || undefined,
      remoteDir: form.remoteDir.trim(),
      hour: Number(form.hour),
      minute: Number(form.minute),
      timezone: form.timezone.trim(),
      keep: Number(form.keep),
    };
  }

  async function save() {
    setBusy('save');
    setMsg('');
    setErr('');
    try {
      const res = await fetch('/api/admin/backup', {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload()),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || '保存失败');
      setHasPassword(Boolean(data.settings?.hasPassword));
      setForm((prev) => ({ ...prev, password: '' }));
      setMsg('已保存');
      router.refresh();
    } catch (e) {
      setErr(e instanceof Error ? e.message : '保存失败');
    } finally {
      setBusy('');
    }
  }

  async function test() {
    setBusy('test');
    setMsg('');
    setErr('');
    try {
      const res = await fetch('/api/admin/backup/test', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload()),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || '连接失败');
      setMsg('连接正常：已确认目录可读写');
    } catch (e) {
      setErr(e instanceof Error ? e.message : '连接失败');
    } finally {
      setBusy('');
    }
  }

  async function runNow() {
    if (!confirm('立即打包数据库与图片并上传到 WebDAV？')) return;
    setBusy('run');
    setMsg('');
    setErr('');
    try {
      const res = await fetch('/api/admin/backup/run', { method: 'POST' });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || '备份失败');
      const result = data.result || {};
      setMsg(`备份完成：${result.file}（${formatBytes(Number(result.size))}，清理旧备份 ${Number(result.removed) || 0} 份）`);
      router.refresh();
    } catch (e) {
      setErr(e instanceof Error ? e.message : '备份失败');
    } finally {
      setBusy('');
    }
  }

  const statusTone =
    initial.lastStatus === 'success'
      ? 'border-[#cfe9dd] bg-[#f2fbf7] text-[#3c8b68]'
      : initial.lastStatus === 'failed'
        ? 'border-[#f3d2d8] bg-[#fdf5f6] text-[#b4546a]'
        : 'border-[#e8edf4] bg-[#f8fafc] text-[#6b7789]';

  return (
    <div className="pv-card space-y-4 p-5">
      <div>
        <div className="flex items-center justify-between gap-3">
          <h2 className="text-[13px] font-medium text-[#6b7789]">自动备份</h2>
          <label className="flex items-center gap-2 text-[12px] text-[#6b7789]">
            <input
              type="checkbox"
              checked={form.enabled}
              onChange={(e) => setForm((prev) => ({ ...prev, enabled: e.target.checked }))}
              className="h-3.5 w-3.5 accent-[#4f86d6]"
            />
            启用每日自动备份
          </label>
        </div>
        <p className="mt-1 text-[12px] leading-5 text-[#98a3b3]">
          默认对接坚果云 WebDAV：地址 <code>https://dav.jianguoyun.com/dav/</code>，账号填登录邮箱，密码填「应用密码」。
          备份包含数据库一致性快照与全部图片，按保留份数自动清理旧文件。
        </p>
      </div>

      <div className="grid gap-3 sm:grid-cols-2">
        <label className="block sm:col-span-2">
          <span className="pv-label">WebDAV 地址</span>
          <input className="pv-input" value={form.url} onChange={set('url')} placeholder="https://dav.jianguoyun.com/dav/" />
        </label>
        <label className="block">
          <span className="pv-label">账号（邮箱）</span>
          <input className="pv-input" value={form.username} onChange={set('username')} autoComplete="off" />
        </label>
        <label className="block">
          <span className="pv-label">应用密码</span>
          <input
            className="pv-input"
            type="password"
            value={form.password}
            onChange={set('password')}
            autoComplete="new-password"
            placeholder={hasPassword ? '已设置，留空保持不变' : '坚果云 → 账户信息 → 安全选项 → 应用密码'}
          />
        </label>
        <label className="block">
          <span className="pv-label">远程目录</span>
          <input className="pv-input" value={form.remoteDir} onChange={set('remoteDir')} placeholder="promptvault" />
        </label>
        <label className="block">
          <span className="pv-label">保留份数</span>
          <input className="pv-input" type="number" min={1} max={30} value={form.keep} onChange={set('keep')} />
        </label>
        <label className="block">
          <span className="pv-label">每日时刻（时 / 分）</span>
          <div className="flex gap-2">
            <input className="pv-input" type="number" min={0} max={23} value={form.hour} onChange={set('hour')} aria-label="小时" />
            <input className="pv-input" type="number" min={0} max={59} value={form.minute} onChange={set('minute')} aria-label="分钟" />
          </div>
        </label>
        <label className="block">
          <span className="pv-label">时区</span>
          <input className="pv-input" value={form.timezone} onChange={set('timezone')} placeholder="Asia/Shanghai" />
        </label>
      </div>

      <div className={`rounded-lg border px-3 py-2 text-[12.5px] ${statusTone}`}>
        <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
          <span>上次备份：{formatTime(initial.lastRunAt)}</span>
          <span>
            结果：
            {initial.lastStatus === 'success' ? '成功' : initial.lastStatus === 'failed' ? '失败' : '从未运行'}
          </span>
          {initial.lastStatus === 'success' ? (
            <>
              <span>文件：{initial.lastFile || '—'}</span>
              <span>体积：{formatBytes(initial.lastSize)}</span>
              <span>耗时：{initial.lastDurationMs ? `${(initial.lastDurationMs / 1000).toFixed(1)}s` : '—'}</span>
            </>
          ) : null}
        </div>
        {initial.lastStatus === 'failed' && initial.lastError ? (
          <p className="mt-1 break-all">错误：{initial.lastError}</p>
        ) : null}
      </div>

      {msg ? <p className="rounded-lg border border-[#cfe9dd] bg-[#f2fbf7] px-3 py-2 text-[12.5px] text-[#3c8b68]">{msg}</p> : null}
      {err ? <p className="rounded-lg border border-[#f3d2d8] bg-[#fdf5f6] px-3 py-2 text-[12.5px] text-[#b4546a]">{err}</p> : null}

      <div className="flex flex-wrap gap-2">
        <button type="button" onClick={save} disabled={Boolean(busy)} className="pv-btn pv-btn-primary">
          {busy === 'save' ? '保存中…' : '保存设置'}
        </button>
        <button type="button" onClick={test} disabled={Boolean(busy)} className="pv-btn">
          {busy === 'test' ? '测试中…' : '测试连接'}
        </button>
        <button type="button" onClick={runNow} disabled={Boolean(busy)} className="pv-btn">
          {busy === 'run' ? '备份中…' : '立即备份'}
        </button>
      </div>
      <p className="text-[11.5px] leading-5 text-[#a3adbb]">
        建议先「测试连接」再「立即备份」，确认可用后勾选启用。恢复：解压归档到 <code>DATA_DIR</code>，重启容器即可；
        归档不含 <code>.session-secret</code>，恢复后需要重新登录。
      </p>
    </div>
  );
}
