import { isSameOrigin } from '@/lib/auth';
import { getSession } from '@/lib/auth';
import { apiError } from '@/lib/http';
import { isUploadReferenced } from '@/lib/queries';
import { unlinkUpload } from '@/lib/media';
import { deleteUploadSchema, firstError, roleSchema } from '@/lib/validators';
import { storeUpload, UploadError, uploadMaxMb } from '@/lib/uploads';
import { badJson, forbidden, noStore, unauthorized } from '../_lib/v1';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/**
 * v1 图片上传。鉴权与 v1 写接口一致（管理员 Bearer 或 Web Cookie），不向客户端暴露站内路由细节。
 * multipart 字段：`file`（必填）、`role`（example/reference/generated，默认 example）。
 * 成功返回已有文件引用与媒体 URL，后续在 POST/PATCH prompts 的 images[] 中引用。
 */
export async function POST(req: Request) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  let form: FormData;
  try {
    form = await req.formData();
  } catch {
    return apiError('VALIDATION_ERROR', '请求必须是 multipart/form-data');
  }
  const file = form.get('file');
  if (!(file instanceof File)) return apiError('VALIDATION_ERROR', '缺少文件字段 file');
  const roleParsed = roleSchema.safeParse(form.get('role') || 'example');
  if (!roleParsed.success) return apiError('VALIDATION_ERROR', firstError(roleParsed.error));

  try {
    const stored = await storeUpload(file, roleParsed.data);
    return noStore(
      {
        upload: stored,
        limits: { uploadMaxMb: uploadMaxMb() },
      },
      201,
    );
  } catch (error) {
    if (error instanceof UploadError) return apiError(error.status === 413 ? 'PAYLOAD_TOO_LARGE' : 'VALIDATION_ERROR', error.message, error.status);
    throw error;
  }
}

/** 删除尚未被提示词/收藏夹引用的上传文件；被引用返回 409，不能仅删记录或只删文件。 */
export async function DELETE(req: Request) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }
  const parsed = deleteUploadSchema.safeParse(body);
  if (!parsed.success) return apiError('VALIDATION_ERROR', firstError(parsed.error));
  const { filePath, thumbPath } = parsed.data;
  if (!filePath.startsWith('original/') || !thumbPath.startsWith('thumb/')) {
    return apiError('VALIDATION_ERROR', '路径目录不合法：原图必须在 original/，缩略图必须在 thumb/');
  }
  if (isUploadReferenced(filePath) || isUploadReferenced(thumbPath)) {
    return apiError('CONFLICT', '图片正在被使用，无法删除', 409);
  }
  unlinkUpload(filePath);
  unlinkUpload(thumbPath);
  return noStore({ deleted: true });
}
