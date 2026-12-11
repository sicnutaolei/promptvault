import { NextResponse } from 'next/server';
import type { z } from 'zod';
import { apiError } from '@/lib/http';
import { firstError } from '@/lib/validators';
import type { getPromptDetail } from '@/lib/queries';
import { mediaUrl } from '@/lib/urls';

/**
 * v1 写接口的共享件：资源映射与错误响应。
 * 放在 `_lib` 下，Next 不会把它当成路由。
 */

type PromptDetailWithVisibility = NonNullable<ReturnType<typeof getPromptDetail>>;

/** DB 行（snake_case）→ v1 对外结构（camelCase + 绝对媒体地址）。字段与 SQL 列一一对应。 */
export function toV1Prompt(prompt: PromptDetailWithVisibility) {
  return {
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
}

export function unauthorized() {
  return apiError('UNAUTHORIZED', '未登录或 token 已失效', 401);
}

export function forbidden(message = '来源不合法') {
  return apiError('FORBIDDEN', message, 403);
}

export function notFound(message = '提示词不存在') {
  return apiError('NOT_FOUND', message, 404);
}

/** zod 校验失败：保留 field 级错误，不把 SQL 错误透出去。 */
export function validationFailed(error: z.ZodError) {
  return NextResponse.json(
    {
      ok: false,
      code: 'VALIDATION_ERROR',
      error: firstError(error),
      fields: error.flatten().fieldErrors,
    },
    { status: 400 },
  );
}

export function badJson() {
  return apiError('VALIDATION_ERROR', '请求体必须是 JSON', 400);
}

export function noStore(data: Record<string, unknown>, status = 200) {
  return NextResponse.json(
    { ok: true, ...data },
    { status, headers: { 'Cache-Control': 'no-store' } },
  );
}
