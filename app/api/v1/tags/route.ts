import { NextResponse } from 'next/server';
import { listPublicTags } from '@/lib/queries';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 公开标签及计数，供客户端渲染筛选条。 */
export function GET() {
  const items = listPublicTags();
  return NextResponse.json(
    { ok: true, items },
    { headers: { 'Cache-Control': 'public, max-age=60, stale-while-revalidate=120' } },
  );
}
