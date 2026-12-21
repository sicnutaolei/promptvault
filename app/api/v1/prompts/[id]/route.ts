import { NextResponse } from 'next/server';
import { getSession, isSameOrigin } from '@/lib/auth';
import { apiError, parseId } from '@/lib/http';
import { deletePrompt, updatePrompt } from '@/lib/mutations';
import { getPromptDetail } from '@/lib/queries';
import { v1PromptPatchSchema, v1PromptSchema } from '@/lib/validators';
import type { PromptInput } from '@/lib/mutations';
import {
  badJson,
  forbidden,
  noStore,
  notFound,
  toV1Prompt,
  unauthorized,
  validateImageRefs,
  validationFailed,
} from '../../_lib/v1';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 单条详情；私有项需要 Cookie 或 Bearer，否则一律 404，避免泄露存在性。 */
export async function GET(_req: Request, { params }: { params: Promise<{ id: string }> }) {
  const id = Number((await params).id);
  if (!Number.isInteger(id) || id <= 0) return notFound();

  const prompt = getPromptDetail(id);
  if (!prompt) return notFound();

  if (!prompt.publiclyVisible) {
    const session = await getSession();
    if (!session) return notFound();
  }

  return NextResponse.json(
    { ok: true, prompt: toV1Prompt(prompt) },
    {
      headers: { 'Cache-Control': prompt.publiclyVisible ? 'public, max-age=30' : 'private, no-store' },
    },
  );
}

/**
 * 局部更新（PATCH，推荐）。只覆盖请求体中出现的字段，未出现的字段保持当前值；
 * `images` 省略时保留现有图片，显式传 `[]` 才清空（清空会按既有生命周期删除不再引用的文件）。
 */
export async function PATCH(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  const id = parseId((await params).id);
  if (!id) return notFound();
  const current = getPromptDetail(id);
  if (!current) return notFound();

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }

  const parsed = v1PromptPatchSchema.safeParse(body);
  if (!parsed.success) return validationFailed(parsed.error);
  const d = parsed.data;

  if (d.images !== undefined) {
    const imageError = validateImageRefs(d.images);
    if (imageError) return apiError('VALIDATION_ERROR', imageError, 400);
  }

  const images: NonNullable<PromptInput['images']> = d.images !== undefined
    ? d.images
    : current.images.map((img) => ({ role: img.role, filePath: img.file_path, thumbPath: img.thumb_path }));

  const updated = updatePrompt(id, {
    title: d.title ?? current.title,
    type: d.type ?? current.type,
    positive_prompt: d.positive_prompt ?? current.positive_prompt,
    negative_prompt: d.negative_prompt !== undefined ? d.negative_prompt : current.negative_prompt,
    model: d.model !== undefined ? d.model : current.model,
    sampler: d.sampler !== undefined ? d.sampler : current.sampler,
    steps: d.steps !== undefined ? d.steps : current.steps,
    cfg_scale: d.cfg_scale !== undefined ? d.cfg_scale : current.cfg_scale,
    seed: d.seed !== undefined ? d.seed : current.seed,
    width: d.width !== undefined ? d.width : current.width,
    height: d.height !== undefined ? d.height : current.height,
    lora: d.lora !== undefined ? d.lora : current.lora,
    source_url: d.source_url !== undefined ? d.source_url : current.source_url,
    notes: d.notes !== undefined ? d.notes : current.notes,
    visibility: d.visibility ?? current.visibility,
    tags: d.tags !== undefined ? d.tags : current.tags,
    images,
  });
  if (!updated) return notFound();

  const detail = getPromptDetail(id);
  if (!detail) return apiError('INTERNAL_ERROR', '更新成功但读取失败', 500);
  return noStore({ prompt: toV1Prompt(detail) });
}

/**
 * 全量更新（PUT，兼容旧客户端）。除 `images` 外，未提供的可选字段会被写成 NULL / 默认值；
 * 新客户端应使用 PATCH，避免覆盖其他端刚写入的字段。
 */
export async function PUT(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  const id = parseId((await params).id);
  if (!id) return notFound();

  const current = getPromptDetail(id);
  if (!current) return notFound();

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }

  const parsed = v1PromptSchema.safeParse(body);
  if (!parsed.success) return validationFailed(parsed.error);

  const input = parsed.data;
  if (input.images !== undefined) {
    const imageError = validateImageRefs(input.images);
    if (imageError) return apiError('VALIDATION_ERROR', imageError, 400);
  }
  const images = input.images !== undefined
    ? input.images
    : current.images.map((img) => ({ role: img.role, filePath: img.file_path, thumbPath: img.thumb_path }));

  const updated = updatePrompt(id, {
    title: input.title,
    type: input.type ?? current.type,
    positive_prompt: input.positive_prompt,
    negative_prompt: input.negative_prompt ?? null,
    model: input.model ?? null,
    sampler: input.sampler ?? null,
    steps: input.steps ?? null,
    cfg_scale: input.cfg_scale ?? null,
    seed: input.seed ?? null,
    width: input.width ?? null,
    height: input.height ?? null,
    lora: input.lora ?? null,
    source_url: input.source_url ?? null,
    notes: input.notes ?? null,
    visibility: input.visibility ?? 'public',
    tags: input.tags ?? [],
    images,
  });
  if (!updated) return notFound();

  const detail = getPromptDetail(id);
  if (!detail) return apiError('INTERNAL_ERROR', '更新成功但读取失败', 500);
  return noStore({ prompt: toV1Prompt(detail) });
}

/** 删除提示词；图片清理沿用 lib/mutations.deletePrompt 的既有生命周期。 */
export async function DELETE(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  const id = parseId((await params).id);
  if (!id) return notFound();

  if (!deletePrompt(id)) return notFound();
  return noStore({ deletedId: id });
}
