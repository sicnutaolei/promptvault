import { NextResponse } from 'next/server';
import { getSession, isSameOrigin } from '@/lib/auth';
import { apiError } from '@/lib/http';
import { createPrompt } from '@/lib/mutations';
import { decodeFeedCursor, getPromptDetail, listPublicPromptsFeed } from '@/lib/queries';
import { v1PromptSchema } from '@/lib/validators';
import { mediaUrl } from '@/lib/urls';
import { badJson, forbidden, noStore, toV1Prompt, unauthorized, validateImageRefs, validationFailed } from '../_lib/v1';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 公开提示词流：游标分页，适合移动端无限滚动。 */
export async function GET(req: Request) {
  const sp = new URL(req.url).searchParams;
  const rawLimit = Number(sp.get('limit'));
  const limit = Number.isFinite(rawLimit) && rawLimit > 0 ? Math.min(Math.trunc(rawLimit), 60) : 24;
  const cursorParam = sp.get('cursor')?.trim();
  const cursor = cursorParam ? decodeFeedCursor(cursorParam) : null;
  if (cursorParam && !cursor) return apiError('VALIDATION_ERROR', 'cursor 无效');

  const { items, nextCursor } = listPublicPromptsFeed({
    limit,
    cursor,
    q: sp.get('q')?.trim() || undefined,
    tag: sp.get('tag') || undefined,
  });

  return NextResponse.json(
    {
      ok: true,
      items: items.map((item) => ({
        id: item.id,
        title: item.title,
        tags: item.tags,
        thumbUrl: mediaUrl(item.thumb),
        updatedAt: item.updated_at,
      })),
      nextCursor,
    },
    { headers: { 'Cache-Control': 'public, max-age=10, stale-while-revalidate=30' } },
  );
}

/**
 * 新建提示词。请求体字段与 `promptSchema` / SQL 列名一致（snake_case），响应为 v1 camelCase 资源。
 * 写操作需要登录；Web 用 Cookie，原生端用 Bearer，二者都由 getSession() 统一识别。
 */
export async function POST(req: Request) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }

  const parsed = v1PromptSchema.safeParse(body);
  if (!parsed.success) return validationFailed(parsed.error);
  const imageError = validateImageRefs(parsed.data.images);
  if (imageError) return apiError('VALIDATION_ERROR', imageError, 400);

  const created = createPrompt(parsed.data);
  const detail = getPromptDetail(created.id);
  if (!detail) return apiError('INTERNAL_ERROR', '创建成功但读取失败', 500);
  return noStore({ prompt: toV1Prompt(detail) }, 201);
}
