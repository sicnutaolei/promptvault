import fs from 'node:fs';
import { NextResponse } from 'next/server';
import type { z } from 'zod';
import { apiError } from '@/lib/http';
import { firstError } from '@/lib/validators';
import type { getPromptDetail } from '@/lib/queries';
import { mediaUrl } from '@/lib/urls';
import { resolveUploadPath } from '@/lib/media';
import type { CollectionCard, CollectionRow } from '@/lib/types';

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
      // 原生端编辑图片需要原样回传引用；值与已公开的 /media/ 路径信息等价，不含宿主机绝对路径。
      filePath: img.file_path,
      thumbPath: img.thumb_path,
      sortOrder: img.sort_order,
    })),
  };
}

/** 收藏夹行 → v1 资源。cover 与 media 保持相对路径字段，同时给绝对/站内媒体 URL 供客户端直接加载。 */
export function toV1Collection(collection: CollectionCard | (CollectionRow & { prompt_count?: number })) {
  const count = 'prompt_count' in collection && typeof collection.prompt_count === 'number'
    ? collection.prompt_count
    : undefined;
  return {
    id: collection.id,
    name: collection.name,
    slug: collection.slug,
    description: collection.description,
    isPublic: collection.is_public === 1,
    coverPath: collection.cover_path,
    coverThumbPath: collection.cover_thumb_path,
    coverUrl: mediaUrl(collection.cover_path),
    coverThumbUrl: mediaUrl(collection.cover_thumb_path),
    promptCount: count ?? 0,
    sortOrder: collection.sort_order,
    createdAt: collection.created_at,
    updatedAt: collection.updated_at,
  };
}

interface ImageRef {
  filePath: string;
  thumbPath: string;
}

/** 返回第一条非法图片引用的说明；全部存在且目录匹配时返回 null。 */
export function validateImageRefs(images: ImageRef[] | undefined): string | null {
  for (const image of images || []) {
    if (!image.filePath.startsWith('original/') || !image.thumbPath.startsWith('thumb/')) {
      return '图片路径目录不合法：原图必须在 original/，缩略图必须在 thumb/';
    }
    for (const rel of [image.filePath, image.thumbPath]) {
      const abs = resolveUploadPath(rel);
      if (!abs || !fs.existsSync(abs)) return `图片文件不存在：${rel}`;
    }
  }
  return null;
}

/** 收藏夹封面要么都不传，要么同时提供两张真实存在的文件；显式传 null 表示移除封面。 */
export function validateCoverRefs(
  coverPath: string | null | undefined,
  coverThumbPath: string | null | undefined,
  anyProvided: boolean,
): string | null {
  if (!anyProvided) return null;
  // 局部更新里只要出现封面字段，就必须同时显式给出两个键；只给一个会留下错配状态。
  if (coverPath === undefined || coverThumbPath === undefined) {
    return '封面原图与缩略图必须同时提供或同时移除';
  }
  if (coverPath === null || coverThumbPath === null || coverPath === '' || coverThumbPath === '') {
    if ((coverPath === null || coverPath === '') && (coverThumbPath === null || coverThumbPath === '')) return null;
    return '封面原图与缩略图必须同时提供或同时移除';
  }
  if (!coverPath.startsWith('original/') || !coverThumbPath.startsWith('thumb/')) {
    return '封面路径目录不合法：原图必须在 original/，缩略图必须在 thumb/';
  }
  for (const rel of [coverPath, coverThumbPath]) {
    const abs = resolveUploadPath(rel);
    if (!abs || !fs.existsSync(abs)) return `封面文件不存在：${rel}`;
  }
  return null;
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
