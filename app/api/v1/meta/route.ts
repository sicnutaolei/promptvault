import { NextResponse } from 'next/server';
import { SITE_NAME, siteUrl } from '@/lib/site';
import { SESSION_MAX_AGE } from '@/lib/auth';

export const dynamic = 'force-dynamic';

/**
 * 客户端能力协商入口：原生端启动时先读这里，决定用哪套认证、分页上限与可用功能。
 */
export function GET() {
  const uploadMaxMb = Number(process.env.UPLOAD_MAX_MB) || 10;
  return NextResponse.json(
    {
      ok: true,
      api: { version: 1, minClient: 1 },
      site: { name: SITE_NAME, url: siteUrl() },
      auth: { modes: ['cookie', 'bearer'], tokenTtlSeconds: SESSION_MAX_AGE },
      features: {
        search: true,
        fts: true,
        tags: true,
        upload: true,
        admin: true,
        backup: true,
        collections: true,
        sitemap: true,
      },
      limits: { pageSize: 24, maxPageSize: 60, uploadMaxMb },
      generatedAt: new Date().toISOString(),
    },
    { headers: { 'Cache-Control': 'public, max-age=60' } },
  );
}
