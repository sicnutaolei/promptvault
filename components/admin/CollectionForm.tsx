'use client';

import { useRouter } from 'next/navigation';
import { useEffect, useMemo, useRef, useState } from 'react';
import type { CollectionRow } from '@/lib/types';
import { mediaUrl } from '@/lib/urls';
import ImageImportZone from './ImageImportZone';
import { deleteUpload, uploadImage, UPLOAD_ACCEPT, validateImageFile } from './upload';

export interface PromptOption { id: number; title: string; visibility: string }

interface CoverValue { filePath: string; thumbPath: string; persisted: boolean }
interface CoverJob { status: 'uploading' | 'error'; file: File; previewUrl: string; error?: string; token: number }

const IMPORT_HINT = '支持 Ctrl+V 粘贴图片，也可以拖拽或选择本地文件（先点击此区域聚焦）';

export default function CollectionForm({
  mode, initial, promptOptions = [], selectedIds = [],
}: { mode: 'create' | 'edit'; initial?: CollectionRow; promptOptions?: PromptOption[]; selectedIds?: number[] }) {
  const router = useRouter();
  const [name, setName] = useState(initial?.name || '');
  const [description, setDescription] = useState(initial?.description || '');
  const [sortOrder, setSortOrder] = useState(initial ? String(initial.sort_order) : '');
  const [cover, setCover] = useState<CoverValue | null>(() => (
    initial?.cover_path
      ? { filePath: initial.cover_path, thumbPath: initial.cover_thumb_path || initial.cover_path, persisted: true }
      : null
  ));
  const [coverJob, setCoverJob] = useState<CoverJob | null>(null);
  const [ids, setIds] = useState<number[]>(selectedIds);
  const [filter, setFilter] = useState('');
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState('');
  const [err, setErr] = useState('');

  const fileRef = useRef<HTMLInputElement>(null);
  const coverRef = useRef<CoverValue | null>(cover);
  coverRef.current = cover;
  const coverJobRef = useRef<CoverJob | null>(coverJob);
  coverJobRef.current = coverJob;
  const coverTokenRef = useRef(0);
  const previewUrlsRef = useRef(new Set<string>());
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      for (const url of previewUrlsRef.current) URL.revokeObjectURL(url);
      previewUrlsRef.current.clear();
    };
  }, []);

  const filtered = useMemo(
    () => promptOptions.filter((p) => !filter || p.title.toLowerCase().includes(filter.toLowerCase())),
    [promptOptions, filter],
  );

  function releasePreview(url?: string) {
    if (!url) return;
    URL.revokeObjectURL(url);
    previewUrlsRef.current.delete(url);
  }

  function startCoverUpload(file: File) {
    if (busy) return;
    setErr(''); setMsg('');
    const prevJob = coverJobRef.current;
    if (prevJob) releasePreview(prevJob.previewUrl);
    coverTokenRef.current += 1;
    const token = coverTokenRef.current;
    let previewUrl = '';
    try {
      previewUrl = URL.createObjectURL(file);
      previewUrlsRef.current.add(previewUrl);
    } catch {
      previewUrl = '';
    }
    const invalid = validateImageFile(file);
    if (invalid) {
      setCoverJob({ status: 'error', file, previewUrl, error: invalid, token });
      return;
    }
    setCoverJob({ status: 'uploading', file, previewUrl, token });
    void runCoverUpload(file, token, previewUrl);
  }

  async function runCoverUpload(file: File, token: number, previewUrl: string) {
    try {
      const up = await uploadImage(file, 'example');
      if (!mountedRef.current) return;
      if (coverTokenRef.current !== token) {
        // 已被更新的选择/取消操作取代：清掉这次多传的文件。
        releasePreview(previewUrl);
        void deleteUpload(up.filePath, up.thumbPath).catch(() => {});
        return;
      }
      const previous = coverRef.current;
      if (previous && !previous.persisted) {
        // 只清理本次会话上传但尚未保存的封面；已入库的旧封面由服务端在保存时清理。
        void deleteUpload(previous.filePath, previous.thumbPath).catch(() => {});
      }
      releasePreview(previewUrl);
      setCover({ filePath: up.filePath, thumbPath: up.thumbPath, persisted: false });
      setCoverJob(null);
    } catch (e) {
      if (!mountedRef.current) return;
      if (coverTokenRef.current !== token) {
        releasePreview(previewUrl);
        return;
      }
      setCoverJob({ status: 'error', file, previewUrl, error: e instanceof Error ? e.message : '上传失败', token });
    }
  }

  function retryCover() {
    const job = coverJobRef.current;
    if (!job) return;
    startCoverUpload(job.file);
  }

  function cancelCoverJob() {
    const job = coverJobRef.current;
    if (!job) return;
    coverTokenRef.current += 1;
    releasePreview(job.previewUrl);
    setCoverJob(null);
    setErr('');
  }

  async function removeCover() {
    if (busy) return;
    setErr(''); setMsg('');
    const job = coverJobRef.current;
    if (job) {
      coverTokenRef.current += 1;
      releasePreview(job.previewUrl);
      setCoverJob(null);
    }
    const current = coverRef.current;
    if (!current) return;
    if (!current.persisted) {
      try {
        await deleteUpload(current.filePath, current.thumbPath);
      } catch (e) {
        if (!mountedRef.current) return;
        setErr(e instanceof Error ? e.message : '移除封面失败');
        return;
      }
      if (mountedRef.current) setCover(null);
    } else {
      // 已入库的封面只清空本地状态，保存时传 null 由服务端删除旧文件。
      if (mountedRef.current) {
        setCover(null);
        setMsg('已移除封面，保存后生效');
      }
    }
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setErr(''); setMsg('');
    if (coverJob) {
      if (coverJob.status === 'uploading') { setErr('封面上传中，请稍候再保存'); return; }
      setErr('封面上传失败，请重试或取消后再保存');
      return;
    }
    if (!name.trim()) { setErr('名称必填'); return; }
    setBusy(true);
    try {
      const parsedSort = Number(sortOrder);
      const body: Record<string, unknown> = {
        name: name.trim(),
        description: description.trim() || null,
        sort_order: sortOrder.trim() !== '' && Number.isFinite(parsedSort) ? parsedSort : undefined,
      };
      if (mode === 'edit') {
        body.cover_path = cover?.filePath ?? null;
        body.cover_thumb_path = cover?.thumbPath ?? null;
      } else if (cover) {
        body.cover_path = cover.filePath;
        body.cover_thumb_path = cover.thumbPath;
      }
      const res = await fetch(mode === 'edit' ? `/api/admin/collections/${initial!.id}` : '/api/admin/collections', {
        method: mode === 'edit' ? 'PATCH' : 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || '保存失败');
      if (mode === 'edit') {
        const r2 = await fetch(`/api/admin/collections/${initial!.id}/prompts`, {
          method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ promptIds: ids }),
        });
        if (!r2.ok) throw new Error('收藏夹已保存，但提示词关联失败');
      }
      router.push('/admin/collections');
      router.refresh();
    } catch (e2) { setErr(e2 instanceof Error ? e2.message : '保存失败'); }
    finally { setBusy(false); }
  }

  const coverPreview = coverJob?.previewUrl || (cover ? mediaUrl(cover.thumbPath) : null);

  return (
    <form onSubmit={submit} className="mx-auto max-w-[760px] space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-[20px] font-semibold text-[#2f3a4a]">{mode === 'edit' ? '编辑收藏夹' : '新建收藏夹'}</h1>
        <div className="flex gap-2">
          <button type="button" onClick={() => router.push('/admin/collections')} className="pv-btn">返回</button>
          <button type="submit" disabled={busy} className="pv-btn pv-btn-primary">{busy ? '保存中…' : '保存'}</button>
        </div>
      </div>
      {msg ? <p className="rounded-lg border border-[#cfe9dd] bg-[#f2fbf7] px-3 py-2 text-[12.5px] text-[#3c8b68]">{msg}</p> : null}
      {err ? <p className="rounded-lg border border-[#f3d2d8] bg-[#fdf5f6] px-3 py-2 text-[12.5px] text-[#b4546a]">{err}</p> : null}

      <div className="pv-card grid gap-4 p-5 sm:grid-cols-2">
        <div>
          <label className="pv-label" htmlFor="name">名称 *</label>
          <input id="name" className="pv-input" value={name} onChange={(e) => setName(e.target.value)} required />
        </div>
        <div>
          <label className="pv-label" htmlFor="sort">排序（小的在前，留空置末）</label>
          <input id="sort" type="number" step="10" className="pv-input" value={sortOrder} onChange={(e) => setSortOrder(e.target.value)} placeholder="自动" />
        </div>
        <div className="sm:col-span-2">
          <label className="pv-label" htmlFor="desc">备注</label>
          <textarea id="desc" className="pv-input min-h-[90px]" value={description} onChange={(e) => setDescription(e.target.value)} />
        </div>
        <div className="sm:col-span-2">
          <label className="pv-label">封面</label>
          <ImageImportZone disabled={busy} onFiles={(files) => { if (files[0]) startCoverUpload(files[0]); }}>
            <div className="flex flex-wrap items-center gap-3">
              <div className="relative h-20 w-32 shrink-0 overflow-hidden rounded-lg border border-[#ebeff5] bg-[#fbfcfe]">
                {coverPreview ? (
                  // eslint-disable-next-line @next/next/no-img-element
                  <img src={coverPreview} alt="封面" className="h-full w-full object-cover" />
                ) : (
                  <div className="grid h-full place-items-center text-[11px] text-[#a3adbb]">
                    {coverJob?.status === 'uploading' ? '上传中…' : coverJob?.status === 'error' ? '上传失败' : '无封面'}
                  </div>
                )}
                {coverJob ? (
                  <div className="absolute inset-0 grid place-items-center bg-white/70 text-[11px] text-[#4f86d6]">
                    {coverJob.status === 'uploading' ? '上传中…' : '上传失败'}
                  </div>
                ) : null}
              </div>
              <input ref={fileRef} type="file" accept={UPLOAD_ACCEPT} className="hidden"
                onChange={(e) => {
                  const f = e.target.files?.[0];
                  if (f) startCoverUpload(f);
                  e.target.value = '';
                }} />
              <button type="button" onClick={() => fileRef.current?.click()} disabled={busy} className="pv-btn">上传封面</button>
              {cover ? <button type="button" onClick={removeCover} disabled={busy} className="pv-btn pv-btn-danger">移除封面</button> : null}
            </div>
            <p className="mt-2 text-[11.5px] text-[#98a3b3]">{IMPORT_HINT}</p>
            {coverJob?.status === 'error' ? (
              <div className="mt-2 flex flex-wrap items-center gap-2">
                <span className="text-[11.5px] text-[#b4546a]">{coverJob.error || '封面上传失败'}</span>
                <button type="button" onClick={retryCover} disabled={busy} className="pv-btn px-2.5 py-1 text-[11.5px]">重试</button>
                <button type="button" onClick={cancelCoverJob} disabled={busy} className="pv-btn px-2.5 py-1 text-[11.5px]">取消</button>
              </div>
            ) : null}
          </ImageImportZone>
        </div>
      </div>

      {mode === 'edit' ? (
        <div className="pv-card p-5">
          <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-[13px] font-medium text-[#6b7789]">收藏夹内容（{ids.length} 条）</h2>
            <input className="pv-input max-w-[220px]" placeholder="过滤标题…" value={filter} onChange={(e) => setFilter(e.target.value)} />
          </div>
          <div className="max-h-[340px] space-y-1 overflow-y-auto pr-1">
            {filtered.length === 0 ? <p className="text-[12.5px] text-[#98a3b3]">没有提示词。</p> : filtered.map((p) => (
              <label key={p.id} className="flex cursor-pointer items-center gap-2 rounded-lg px-2 py-1.5 text-[12.5px] hover:bg-[#f5f8fc]">
                <input type="checkbox" className="h-4 w-4 accent-[#4f86d6]" checked={ids.includes(p.id)}
                  onChange={(e) => setIds((prev) => e.target.checked ? [...prev, p.id] : prev.filter((x) => x !== p.id))} />
                <span className="flex-1 truncate">{p.title}</span>
                {p.visibility === 'private' ? <span className="text-[11px] text-[#a67c2e]">私有</span> : null}
              </label>
            ))}
          </div>
        </div>
      ) : (
        <p className="text-[12px] text-[#98a3b3]">创建后可在编辑页把提示词加入收藏夹。</p>
      )}
    </form>
  );
}
