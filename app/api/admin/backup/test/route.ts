import { isSameOrigin } from '@/lib/auth';
import { guardAdmin, jsonError, jsonOk } from '@/lib/http';
import { backupTestSchema, firstError } from '@/lib/validators';
import { getBackupSettings, isValidTimezone } from '@/lib/backup/config';
import { testConnection } from '@/lib/backup/webdav';
import type { WebDavConfig } from '@/lib/backup/webdav';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 用当前表单值测试连接，未填密码时回退到已保存密码。 */
export async function POST(req: Request) {
  if (!isSameOrigin(req)) return jsonError('来源不合法', 403);
  const auth = await guardAdmin();
  if ('response' in auth) return auth.response;

  let body: unknown = {};
  try {
    body = await req.json();
  } catch {
    /* 允许空体，全部走已保存配置 */
  }
  const parsed = backupTestSchema.safeParse(body ?? {});
  if (!parsed.success) return jsonError(firstError(parsed.error));

  const saved = getBackupSettings();
  if (saved.timezone && !isValidTimezone(saved.timezone)) {
    return jsonError('已保存的时区无效，请先在设置里修正');
  }

  const config: WebDavConfig = {
    url: parsed.data.url || saved.url,
    username: parsed.data.username || saved.username,
    password: parsed.data.password || saved.password,
    remoteDir: parsed.data.remoteDir ?? saved.remoteDir,
  };
  if (!config.url || !config.username || !config.password) {
    return jsonError('请先填写地址、账号与应用密码');
  }

  try {
    const result = await testConnection(config);
    return jsonOk({ result });
  } catch (err) {
    const message = err instanceof Error ? err.message : '连接测试失败';
    return jsonError(message, 502);
  }
}
