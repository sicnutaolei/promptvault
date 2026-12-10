import { isSameOrigin } from '@/lib/auth';
import { guardAdmin, jsonError, jsonOk } from '@/lib/http';
import { isBackupRunning, runBackup } from '@/lib/backup/service';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';
/** 大图库打包 + 上传可能超过默认超时，本地部署不设上限。 */
export const maxDuration = 300;

export async function POST(req: Request) {
  if (!isSameOrigin(req)) return jsonError('来源不合法', 403);
  const auth = await guardAdmin();
  if ('response' in auth) return auth.response;
  if (isBackupRunning()) return jsonError('已有备份任务在进行中', 409);

  try {
    const result = await runBackup({ trigger: 'manual' });
    return jsonOk({ result });
  } catch (err) {
    const message = err instanceof Error ? err.message : '备份失败';
    return jsonError(message, 502);
  }
}
