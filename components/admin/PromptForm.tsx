'use client';

import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import type { ImageRole, PromptDetail, PromptImage } from '@/lib/types';
import { mediaUrl } from '@/lib/urls';
import { firstError, promptSchema } from '@/lib/validators';
import { readV1Error, type V1PromptWriteInput } from '@/lib/v1-types';
import ImageImportZone from './ImageImportZone';
import { deleteUpload, MAX_UPLOAD_MB, uploadImage, UPLOAD_ACCEPT, validateImageFile } from './upload';

export type ImageInput = { role: ImageRole; filePath: string; thumbPath: string };

const ROLES: ImageRole[] = ['example', 'reference', 'generated'];
const ROLE_LABEL: Record<ImageRole, string> = { example: '示例图', reference: '参考图', generated: '生成结果' };
const MAX_CONCURRENT_UPLOADS = 2;
const IMPORT_HINT = '支持 Ctrl+V 粘贴图片，也可以拖拽或选择本地文件（先点击此区域聚焦）';

interface PromptImageItem {
  key: string;
  role: ImageRole;
  status: 'uploading' | 'success' | 'error';
  error?: string;
  filePath?: string;
  thumbPath?: string;
  previewUrl?: string;
  file?: File;
  persisted: boolean;
}

function initialItems(initial?: PromptDetail): PromptImageItem[] {
  return (initial?.images || []).map((i: PromptImage) => ({
    key: `saved:${i.id}:${i.file_path}`,
    role: i.role,
    status: 'success',
    filePath: i.file_path,
    thumbPath: i.thumb_path,
    persisted: true,
  }));
}

export default function PromptForm({ mode, initial }: { mode: 'create' | 'edit'; initial?: PromptDetail }) {
  const router = useRouter();
  const [title, setTitle] = useState(initial?.title || '');
  const [positive, setPositive] = useState(initial?.positive_prompt || '');
  const [negative, setNegative] = useState(initial?.negative_prompt || '');
  const [sourceUrl, setSourceUrl] = useState(initial?.source_url || '');
  const [notes, setNotes] = useState(initial?.notes || '');
  const [visibility, setVisibility] = useState<'public' | 'private'>(initial?.visibility || 'public');
  const [tags, setTags] = useState((initial?.tags || []).join(', '));
  const [items, setItems] = useState<PromptImageItem[]>(() => initialItems(initial));
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState('');
  const [err, setErr] = useState('');
  const [fieldErrors, setFieldErrors] = useState<Record<string, string[] | undefined>>({});
  const fileRefs = {
    example: useRef<HTMLInputElement>(null),
    reference: useRef<HTMLInputElement>(null),
    generated: useRef<HTMLInputElement>(null),
  };

  // Upload queue: items keep insertion order; uploads run with bounded concurrency.
  const queueRef = useRef<string[]>([]);
  const pendingRef = useRef(new Map<string, { file: File; role: ImageRole }>());
  const inFlightRef = useRef(new Set<string>());
  const previewsRef = useRef(new Map<string, string>());
  const activeRef = useRef(0);
  const seqRef = useRef(0);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      for (const url of previewsRef.current.values()) URL.revokeObjectURL(url);
      previewsRef.current.clear();
    };
  }, []);

  const fe = (key: string) => fieldErrors[key]?.[0];

  function releasePreview(key: string) {
    const url = previewsRef.current.get(key);
    if (!url) return;
    URL.revokeObjectURL(url);
    previewsRef.current.delete(key);
  }

  function pump() {
    while (mountedRef.current && activeRef.current < MAX_CONCURRENT_UPLOADS && queueRef.current.length > 0) {
      const key = queueRef.current.shift()!;
      const job = pendingRef.current.get(key);
      if (!job) {
        inFlightRef.current.delete(key);
        continue;
      }
      activeRef.current += 1;
      void runUpload(key, job);
    }
  }

  async function runUpload(key: string, job: { file: File; role: ImageRole }) {
    try {
      const up = await uploadImage(job.file, job.role);
      pendingRef.current.delete(key);
      inFlightRef.current.delete(key);
      if (!mountedRef.current) return;
      releasePreview(key);
      setItems((prev) => prev.map((it) => (it.key === key ? {
        ...it,
        status: 'success',
        filePath: up.filePath,
        thumbPath: up.thumbPath,
        previewUrl: undefined,
        file: undefined,
        error: undefined,
      } : it)));
    } catch (e) {
      inFlightRef.current.delete(key);
      if (!mountedRef.current) return;
      setItems((prev) => prev.map((it) => (it.key === key ? {
        ...it,
        status: 'error',
        error: e instanceof Error ? e.message : '上传失败',
      } : it)));
    } finally {
      activeRef.current -= 1;
      if (mountedRef.current) pump();
    }
  }

  function addFiles(role: ImageRole, input: File[] | FileList) {
    const list = Array.from(input);
    if (!list.length) return;
    setErr('');
    setMsg('');
    const added: PromptImageItem[] = [];
    for (const file of list) {
      const key = `local:${++seqRef.current}`;
      let previewUrl: string | undefined;
      try {
        previewUrl = URL.createObjectURL(file);
        previewsRef.current.set(key, previewUrl);
      } catch {
        previewUrl = undefined;
      }
      const invalid = validateImageFile(file);
      if (invalid) {
        added.push({ key, role, status: 'error', error: invalid, previewUrl, persisted: false });
        continue;
      }
      pendingRef.current.set(key, { file, role });
      inFlightRef.current.add(key);
      queueRef.current.push(key);
      added.push({ key, role, status: 'uploading', previewUrl, file, persisted: false });
    }
    setItems((prev) => [...prev, ...added]);
    pump();
  }

  function retryItem(key: string) {
    const job = pendingRef.current.get(key);
    if (!job || inFlightRef.current.has(key)) return;
    setErr('');
    inFlightRef.current.add(key);
    queueRef.current.push(key);
    setItems((prev) => prev.map((it) => (it.key === key ? { ...it, status: 'uploading', error: undefined } : it)));
    pump();
  }

  async function removeItem(item: PromptImageItem) {
    if (item.status === 'uploading') return;
    setErr('');
    // 本次新上传、尚未入库的图可以立刻删；已保存的图只从表单移除，保存成功时由服务端清理文件。
    if (!item.persisted && item.status === 'success' && item.filePath && item.thumbPath) {
      try {
        await deleteUpload(item.filePath, item.thumbPath);
      } catch (e) {
        if (!mountedRef.current) return;
        setErr(e instanceof Error ? e.message : '删除图片失败');
        return;
      }
    } else if (item.persisted) {
      setMsg('已从表单移除，保存后才会删除原图');
    }
    pendingRef.current.delete(item.key);
    inFlightRef.current.delete(item.key);
    releasePreview(item.key);
    setItems((prev) => prev.filter((it) => it.key !== item.key));
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (busy) return;
    setErr(''); setMsg(''); setFieldErrors({});
    if (items.some((it) => it.status === 'uploading')) {
      setErr('图片仍在上传中，请稍候再保存');
      return;
    }
    if (items.some((it) => it.status === 'error')) {
      setErr('有图片上传失败，请重试或移除后再保存');
      return;
    }

    const images: ImageInput[] = items
      .filter((it) => it.status === 'success' && it.filePath && it.thumbPath)
      .map((it) => ({ role: it.role, filePath: it.filePath!, thumbPath: it.thumbPath! }));

    const body: V1PromptWriteInput = {
      title: title.trim(),
      positive_prompt: positive,
      negative_prompt: negative || null,
      source_url: sourceUrl || null,
      notes: notes || null,
      visibility,
      tags: Array.from(new Set(tags.split(/[,，]/).map((t) => t.trim()).filter(Boolean))),
      images,
    };
    // PUT 是全量语义：界面已不再编辑的旧字段必须原样回传，否则会被写成 NULL。
    if (initial) {
      body.type = initial.type;
      body.model = initial.model;
      body.sampler = initial.sampler;
      body.steps = initial.steps;
      body.cfg_scale = initial.cfg_scale;
      body.seed = initial.seed;
      body.width = initial.width;
      body.height = initial.height;
      body.lora = initial.lora;
    }

    const parsed = promptSchema.safeParse(body);
    if (!parsed.success) {
      setErr(firstError(parsed.error));
      setFieldErrors(parsed.error.flatten().fieldErrors);
      return;
    }

    setBusy(true);
    try {
      const res = mode === 'edit'
        ? await fetch(`/api/v1/prompts/${initial!.id}`, {
          method: 'PUT',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body),
        })
        : await fetch('/api/v1/prompts', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body),
        });
      const data: unknown = await res.json().catch(() => null);
      if (!res.ok) {
        const failure = readV1Error(data);
        setErr(failure.error);
        if (failure.fields) setFieldErrors(failure.fields);
        return;
      }
      router.push('/admin/prompts');
      router.refresh();
    } catch (e2) { setErr(e2 instanceof Error ? e2.message : '保存失败'); }
    finally { setBusy(false); }
  }

  const uploadingCount = items.filter((it) => it.status === 'uploading').length;
  const failedCount = items.filter((it) => it.status === 'error').length;

  return (
    <form onSubmit={submit} className="mx-auto max-w-[860px] space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-[20px] font-semibold text-[#2f3a4a]">{mode === 'edit' ? '编辑提示词' : '新建提示词'}</h1>
        <div className="flex gap-2">
          <button type="button" onClick={() => router.push('/admin/prompts')} className="pv-btn">返回</button>
          <button type="submit" disabled={busy} className="pv-btn pv-btn-primary">{busy ? '保存中…' : '保存'}</button>
        </div>
      </div>
      {msg ? <p className="rounded-lg border border-[#cfe9dd] bg-[#f2fbf7] px-3 py-2 text-[12.5px] text-[#3c8b68]">{msg}</p> : null}
      {err ? <p className="rounded-lg border border-[#f3d2d8] bg-[#fdf5f6] px-3 py-2 text-[12.5px] text-[#b4546a]">{err}</p> : null}

      <div className="pv-card grid gap-4 p-5 sm:grid-cols-2">
        <div className="sm:col-span-2">
          <label className="pv-label" htmlFor="title">标题 *</label>
          <input id="title" className="pv-input" value={title} onChange={(e) => setTitle(e.target.value)} required />
          {fe('title') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('title')}</p> : null}
        </div>
        <div>
          <label className="pv-label" htmlFor="vis">可见性</label>
          <select id="vis" className="pv-input" value={visibility} onChange={(e) => setVisibility(e.target.value as 'public' | 'private')}>
            <option value="public">公开（首页展示）</option>
            <option value="private">私有（仅后台可见）</option>
          </select>
          {fe('visibility') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('visibility')}</p> : null}
        </div>
        <div>
          <label className="pv-label" htmlFor="tags">标签（逗号分隔）</label>
          <input id="tags" className="pv-input" value={tags} onChange={(e) => setTags(e.target.value)} placeholder="portrait, cinematic, 赛博朋克" />
          {fe('tags') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('tags')}</p> : null}
        </div>
        <div className="sm:col-span-2">
          <label className="pv-label" htmlFor="pos">正向提示词 *</label>
          <textarea id="pos" className="pv-input min-h-[120px]" value={positive} onChange={(e) => setPositive(e.target.value)} required />
          {fe('positive_prompt') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('positive_prompt')}</p> : null}
        </div>
        <div className="sm:col-span-2">
          <label className="pv-label" htmlFor="neg">负向提示词</label>
          <textarea id="neg" className="pv-input min-h-[80px]" value={negative} onChange={(e) => setNegative(e.target.value)} />
          {fe('negative_prompt') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('negative_prompt')}</p> : null}
        </div>
        <div className="sm:col-span-2">
          <label className="pv-label" htmlFor="src">来源链接</label>
          <input id="src" className="pv-input" value={sourceUrl} onChange={(e) => setSourceUrl(e.target.value)} placeholder="https://…" />
          {fe('source_url') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('source_url')}</p> : null}
        </div>
        <div className="sm:col-span-2">
          <label className="pv-label" htmlFor="notes">备注</label>
          <textarea id="notes" className="pv-input min-h-[80px]" value={notes} onChange={(e) => setNotes(e.target.value)} />
          {fe('notes') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('notes')}</p> : null}
        </div>
      </div>

      <div className="pv-card space-y-4 p-5">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="text-[13px] font-medium text-[#6b7789]">图片（{items.length}）</h2>
            {uploadingCount > 0 ? <span className="text-[11.5px] text-[#4f86d6]">正在上传 {uploadingCount} 张…</span> : null}
            {failedCount > 0 ? <span className="text-[11.5px] text-[#b4546a]">{failedCount} 张上传失败</span> : null}
          </div>
          <p className="mt-1 text-[11.5px] text-[#98a3b3]">图片均为可选，不上传也能保存。支持 jpg / png / webp，单张不超过 {MAX_UPLOAD_MB} MB；点击对应图片区域后可直接 Ctrl+V 粘贴，也可拖拽文件。已有图片在保存成功后才会删除原文件。</p>
          {fe('images') ? <p className="mt-1 text-[11.5px] text-[#b4546a]">{fe('images')}</p> : null}
        </div>
        {ROLES.map((role) => {
          const roleItems = items.filter((it) => it.role === role);
          return (
            <ImageImportZone key={role} disabled={busy} onFiles={(files) => addFiles(role, files)}>
              <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                <span className="text-[12.5px] text-[#5f6b7c]">{ROLE_LABEL[role]}
                  {role === 'reference' ? <span className="ml-2 text-[11px] text-[#98a3b3]">图生图输入图</span> : null}
                </span>
                <div className="flex gap-2">
                  <input ref={fileRefs[role]} type="file" multiple accept={UPLOAD_ACCEPT} className="hidden"
                    onChange={(e) => {
                      const picked = e.target.files;
                      if (picked?.length) addFiles(role, Array.from(picked));
                      e.target.value = '';
                    }} />
                  <button type="button" onClick={() => fileRefs[role].current?.click()} disabled={busy} className="pv-btn px-3 py-1 text-[11.5px]">
                    上传{ROLE_LABEL[role]}
                  </button>
                </div>
              </div>
              <p className="mb-2 text-[11px] text-[#98a3b3]">{IMPORT_HINT}</p>
              <div className="grid gap-2 sm:grid-cols-4">
                {roleItems.map((it) => {
                  const src = it.status === 'success' && it.thumbPath ? mediaUrl(it.thumbPath) : it.previewUrl || null;
                  return (
                    <div key={it.key} className="overflow-hidden rounded-lg border border-[#ebeff5] bg-[#fbfcfe]">
                      <div className="relative aspect-square w-full overflow-hidden">
                        {src ? (
                          // eslint-disable-next-line @next/next/no-img-element
                          <img src={src} alt={ROLE_LABEL[role]} className="h-full w-full object-cover" />
                        ) : (
                          <div className="grid h-full place-items-center text-[10.5px] text-[#a3adbb]">无预览</div>
                        )}
                        {it.status === 'success' ? (
                          <button type="button" onClick={() => removeItem(it)}
                            className="absolute right-1 top-1 rounded-md bg-white/90 px-1.5 py-0.5 text-[11px] text-[#b4546a]">删除</button>
                        ) : null}
                        {it.status === 'uploading' ? (
                          <div className="absolute inset-0 grid place-items-center bg-white/70 text-[11.5px] text-[#4f86d6]">上传中…</div>
                        ) : null}
                        {it.status === 'error' ? (
                          <div className="absolute inset-x-0 bottom-0 bg-[#fdf5f6]/95 px-2 py-1 text-[10.5px] leading-4 text-[#b4546a]">上传失败</div>
                        ) : null}
                      </div>
                      {it.status === 'error' ? (
                        <div className="space-y-1 p-1.5">
                          <p className="break-words text-[10.5px] leading-4 text-[#b4546a]">{it.error || '上传失败'}</p>
                          <div className="flex gap-1.5">
                            {it.file ? (
                              <button type="button" onClick={() => retryItem(it.key)} className="pv-btn px-2 py-0.5 text-[11px]">重试</button>
                            ) : null}
                            <button type="button" onClick={() => removeItem(it)} className="pv-btn px-2 py-0.5 text-[11px]">移除</button>
                          </div>
                        </div>
                      ) : null}
                    </div>
                  );
                })}
                {roleItems.length === 0 ? <p className="text-[11.5px] text-[#a3adbb]">暂无</p> : null}
              </div>
            </ImageImportZone>
          );
        })}
      </div>
    </form>
  );
}
