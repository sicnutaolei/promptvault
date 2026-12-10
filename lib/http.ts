import { NextResponse } from 'next/server';
import { getSession } from './auth';
import type { SessionPayload } from './auth';

export function jsonError(message: string, status = 400, extra: Record<string, unknown> = {}) {
  return NextResponse.json({ error: message, ...extra }, { status });
}

export function jsonOk(data: Record<string, unknown> = {}, status = 200) {
  return NextResponse.json({ ok: true, ...data }, { status });
}

/** v1 接口的结构化错误：保留 `error` 字符串，同时给出可编程的 `code`。 */
export function apiError(code: string, message: string, status = 400) {
  return NextResponse.json({ ok: false, code, error: message }, { status });
}

/** Returns the admin session, or a 401 response to return directly. */
export async function guardAdmin(): Promise<{ session: SessionPayload } | { response: NextResponse }> {
  const session = await getSession();
  if (!session) return { response: jsonError('未登录', 401) };
  return { session };
}

export function parseId(value: string): number | null {
  const id = Number(value);
  return Number.isInteger(id) && id > 0 ? id : null;
}
