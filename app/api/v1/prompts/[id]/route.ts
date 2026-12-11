import { NextResponse } from 'next/server';
import { getSession, isSameOrigin } from '@/lib/auth';
import { apiError, parseId } from '@/lib/http';
import { deletePrompt, updatePrompt } from '@/lib/mutations';
import { getPromptDetail } from '@/lib/queries';
import { promptSchema } from '@/lib/validators';
import { badJson, forbidden, noStore, notFound, toV1Prompt, unauthorized, validationFailed } from '../../_lib/v1';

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
 * 全量更新（PUT）。除 `images` 外，未提供的可选字段会被写成 NULL / 默认值，调用方应先 GET 再合并。
 * `images` 省略时保留现有图片，显式传 `[]` 才清空（清空会按现有生命周期删文件）。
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

  const parsed = promptSchema.safeParse(body);
  if (!parsed.success) return validationFailed(parsed.error);

  const input = parsed.data;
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
