import { NextResponse } from 'next/server';
import bcrypt from 'bcryptjs';
import { getDb } from '@/lib/db';
import {
  checkLoginRate,
  clearLoginFailures,
  clientIp,
  isSameOrigin,
  recordLoginFailure,
  SESSION_MAX_AGE,
  signSession,
} from '@/lib/auth';
import { apiError, jsonError } from '@/lib/http';
import { firstError, tokenRequestSchema } from '@/lib/validators';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/**
 * 原生客户端换取 Bearer token。
 * 与 Web 登录共用账号密码与限流；只返回 token，不下发 Cookie。
 * 预留：后续可在此加入 refresh token 与按设备吊销。
 */
export async function POST(req: Request) {
  if (!isSameOrigin(req)) return jsonError('来源不合法', 403);
  const ip = clientIp(req);
  const limit = checkLoginRate(ip);
  if (limit.blocked) {
    return NextResponse.json(
      { ok: false, code: 'RATE_LIMITED', error: '尝试次数过多，请稍后再试' },
      { status: 429, headers: { 'Retry-After': String(limit.retryAfter) } },
    );
  }

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return apiError('VALIDATION_ERROR', '请求体必须是 JSON');
  }
  const parsed = tokenRequestSchema.safeParse(body);
  if (!parsed.success) return apiError('VALIDATION_ERROR', firstError(parsed.error));

  const row = getDb()
    .prepare('SELECT id, username, password_hash FROM users WHERE username = ?')
    .get(parsed.data.username) as { id: number; username: string; password_hash: string } | undefined;
  const ok = row ? await bcrypt.compare(parsed.data.password, row.password_hash) : false;
  if (!row || !ok) {
    recordLoginFailure(ip);
    return apiError('UNAUTHORIZED', '用户名或密码错误', 401);
  }
  clearLoginFailures(ip);

  // v1 token 与 Web 会话共用密码指纹：改密后旧 token 立即失效。
  const token = await signSession({ uid: row.id, username: row.username }, row.password_hash);
  const expiresAt = new Date(Date.now() + SESSION_MAX_AGE * 1000).toISOString();
  return NextResponse.json(
    {
      ok: true,
      token,
      token_type: 'Bearer',
      expires_in: SESSION_MAX_AGE,
      expires_at: expiresAt,
      user: { id: row.id, username: row.username },
    },
    { headers: { 'Cache-Control': 'no-store' } },
  );
}
