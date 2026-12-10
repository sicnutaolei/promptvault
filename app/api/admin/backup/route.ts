import { NextResponse } from 'next/server';
import { isSameOrigin } from '@/lib/auth';
import { guardAdmin, jsonError, jsonOk } from '@/lib/http';
import { backupSettingsSchema, firstError } from '@/lib/validators';
import { getBackupPublicSettings, isValidTimezone, updateBackupSettings } from '@/lib/backup/config';
import { isBackupRunning } from '@/lib/backup/service';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

export async function GET() {
  const auth = await guardAdmin();
  if ('response' in auth) return auth.response;
  return NextResponse.json({ ok: true, settings: getBackupPublicSettings(), running: isBackupRunning() });
}

export async function PATCH(req: Request) {
  if (!isSameOrigin(req)) return jsonError('来源不合法', 403);
  const auth = await guardAdmin();
  if ('response' in auth) return auth.response;
  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return jsonError('请求体必须是 JSON');
  }
  const parsed = backupSettingsSchema.safeParse(body);
  if (!parsed.success) return jsonError(firstError(parsed.error));
  if (parsed.data.timezone && !isValidTimezone(parsed.data.timezone)) {
    return jsonError('时区无效，请使用 IANA 名称，例如 Asia/Shanghai');
  }
  return jsonOk({ settings: updateBackupSettings(parsed.data) });
}
