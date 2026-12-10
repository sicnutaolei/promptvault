import { NextResponse } from 'next/server';
import { getSession } from '@/lib/auth';
import { apiError } from '@/lib/http';
import { getPromptDetail } from '@/lib/queries';
import { mediaUrl } from '@/lib/urls';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 单条详情；私有项需要 Cookie 或 Bearer，否则一律 404，避免泄露存在性。 */
export async function GET(_req: Request, { params }: { params: Promise<{ id: string }> }) {
  const id = Number((await params).id);
  if (!Number.isInteger(id) || id <= 0) return apiError('NOT_FOUND', '提示词不存在', 404);

  const prompt = getPromptDetail(id);
  if (!prompt) return apiError('NOT_FOUND', '提示词不存在', 404);

  if (!prompt.publiclyVisible) {
    const session = await getSession();
    if (!session) return apiError('NOT_FOUND', '提示词不存在', 404);
  }

  const payload = {
    id: prompt.id,
    title: prompt.title,
    type: prompt.type,
    positivePrompt: prompt.positive_prompt,
    negativePrompt: prompt.negative_prompt,
    model: prompt.model,
    sampler: prompt.sampler,
    steps: prompt.steps,
    cfgScale: prompt.cfg_scale,
    seed: prompt.seed,
    width: prompt.width,
    height: prompt.height,
    lora: prompt.lora,
    sourceUrl: prompt.source_url,
    notes: prompt.notes,
    visibility: prompt.visibility,
    tags: prompt.tags,
    createdAt: prompt.created_at,
    updatedAt: prompt.updated_at,
    images: prompt.images.map((img) => ({
      id: img.id,
      role: img.role,
      url: mediaUrl(img.file_path),
      thumbUrl: mediaUrl(img.thumb_path),
      sortOrder: img.sort_order,
    })),
  };

  return NextResponse.json(
    { ok: true, prompt: payload },
    {
      headers: {
        'Cache-Control': prompt.publiclyVisible ? 'public, max-age=30' : 'private, no-store',
      },
    },
  );
}
