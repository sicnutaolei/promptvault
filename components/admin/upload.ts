import type { ImageRole } from '@/lib/types';
import { isRecord, readErrorMessage } from '@/lib/v1-types';

export interface UploadedImage {
  filePath: string;
  thumbPath: string;
  url: string;
}

const DEFAULT_MAX_MB = 10;
const envMaxMb = Number(process.env.NEXT_PUBLIC_UPLOAD_MAX_MB || DEFAULT_MAX_MB);

/** Mirror of server UPLOAD_MAX_MB for early feedback; the server remains authoritative. */
export const MAX_UPLOAD_MB = Number.isFinite(envMaxMb) && envMaxMb > 0 ? envMaxMb : DEFAULT_MAX_MB;
export const UPLOAD_ACCEPT = 'image/jpeg,image/png,image/webp';
const ACCEPTED_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp']);

/** Client-side pre-check shared by file picker, drag-and-drop and clipboard paste. */
export function validateImageFile(file: File): string | null {
  if (file.size <= 0) return '图片文件为空';
  if (!ACCEPTED_TYPES.has((file.type || '').toLowerCase())) return '仅支持 jpg / png / webp 图片';
  if (file.size > MAX_UPLOAD_MB * 1024 * 1024) return `图片不能超过 ${MAX_UPLOAD_MB} MB`;
  return null;
}

export async function uploadImage(file: File, role: ImageRole): Promise<UploadedImage> {
  const invalid = validateImageFile(file);
  if (invalid) throw new Error(invalid);
  const fd = new FormData();
  fd.append('file', file);
  fd.append('role', role);
  let res: Response;
  try {
    res = await fetch('/api/admin/upload', { method: 'POST', body: fd });
  } catch {
    throw new Error('网络错误，上传失败');
  }
  const data: unknown = await res.json().catch(() => null);
  if (!res.ok) throw new Error(readErrorMessage(data, `上传失败（HTTP ${res.status}）`));
  if (!isRecord(data) || typeof data.filePath !== 'string' || typeof data.thumbPath !== 'string' || typeof data.url !== 'string') {
    throw new Error('上传响应不合法');
  }
  return { filePath: data.filePath, thumbPath: data.thumbPath, url: data.url };
}

export async function deleteUpload(filePath: string, thumbPath: string): Promise<void> {
  let res: Response;
  try {
    res = await fetch('/api/admin/upload', {
      method: 'DELETE',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ filePath, thumbPath }),
    });
  } catch {
    throw new Error('网络错误，无法删除图片');
  }
  if (!res.ok) {
    const data: unknown = await res.json().catch(() => null);
    throw new Error(readErrorMessage(data, `删除图片失败（HTTP ${res.status}）`));
  }
}
