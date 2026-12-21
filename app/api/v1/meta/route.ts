import { NextResponse } from 'next/server';
import { SITE_NAME, siteUrl } from '@/lib/site';
import { SESSION_MAX_AGE } from '@/lib/auth';
import { uploadMaxMb } from '@/lib/uploads';

export const dynamic = 'force-dynamic';

/**
 * 客户端能力协商入口：原生端启动时先读这里，决定用哪套认证、分页上限与可用功能。
 */
export function GET() {
  const uploadMax = uploadMaxMb();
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
        // v2.0 新增能力位：旧客户端忽略未知键即可，新客户端只在为 true 时显示入口。
        promptPatch: true,
        imagePaths: true,
        v1Uploads: true,
        v1Collections: true,
      },
      limits: { pageSize: 24, maxPageSize: 60, uploadMaxMb: uploadMax },
      generatedAt: new Date().toISOString(),
    },
    { headers: { 'Cache-Control': 'public, max-age=60' } },
  );
}
