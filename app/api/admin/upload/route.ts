import { isSameOrigin } from '@/lib/auth';
import { guardAdmin, jsonError, jsonOk } from '@/lib/http';
import { firstError, roleSchema, deleteUploadSchema } from '@/lib/validators';
import { unlinkUpload } from '@/lib/media';
import { isUploadReferenced } from '@/lib/queries';
import { storeUpload, UploadError } from '@/lib/uploads';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

export async function POST(req: Request) {
  if (!isSameOrigin(req)) return jsonError('来源不合法', 403);
  const auth = await guardAdmin();
  if ('response' in auth) return auth.response;
  let form: FormData;
  try {
    form = await req.formData();
  } catch {
    return jsonError('请求必须是 multipart/form-data');
  }
  const file = form.get('file');
  if (!(file instanceof File)) return jsonError('缺少文件字段 file');
  const roleParsed = roleSchema.safeParse(form.get('role') || 'example');
  if (!roleParsed.success) return jsonError(firstError(roleParsed.error));

  try {
    const stored = await storeUpload(file, roleParsed.data);
    // 保留站内后台原有响应形状，避免改动 PromptForm / CollectionForm。
    return jsonOk({
      role: stored.role,
      filePath: stored.filePath,
      thumbPath: stored.thumbPath,
      url: stored.url,
    });
  } catch (error) {
    if (error instanceof UploadError) return jsonError(error.message, error.status);
    throw error;
  }
}

export async function DELETE(req: Request) {
  if (!isSameOrigin(req)) return jsonError('来源不合法', 403);
  const auth = await guardAdmin();
  if ('response' in auth) return auth.response;
  let body: unknown;
  try { body = await req.json(); } catch { return jsonError('请求体必须是 JSON'); }
  const parsed = deleteUploadSchema.safeParse(body);
  if (!parsed.success) return jsonError(firstError(parsed.error));
  if (isUploadReferenced(parsed.data.filePath) || isUploadReferenced(parsed.data.thumbPath)) {
    return jsonError('图片正在被使用，无法删除', 409);
  }
  unlinkUpload(parsed.data.filePath);
  unlinkUpload(parsed.data.thumbPath);
  return jsonOk();
}
