import { NextResponse } from 'next/server';
import { apiError } from '@/lib/http';
import { decodeFeedCursor, listPublicPromptsFeed } from '@/lib/queries';
import { mediaUrl } from '@/lib/urls';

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
