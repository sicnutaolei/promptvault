import { isRecord, readErrorMessage } from '@/lib/v1-types';

export interface UploadedImage {
  filePath: string;
  thumbPath: string;
  url: string;
}

export async function uploadImage(file: File, role: 'example' | 'reference' | 'generated'): Promise<UploadedImage> {
  const fd = new FormData();
  fd.append('file', file);
  fd.append('role', role);
  const res = await fetch('/api/admin/upload', { method: 'POST', body: fd });
  const data: unknown = await res.json().catch(() => null);
  if (!res.ok) throw new Error(readErrorMessage(data, '上传失败'));
  if (!isRecord(data) || typeof data.filePath !== 'string' || typeof data.thumbPath !== 'string' || typeof data.url !== 'string') {
    throw new Error('上传响应不合法');
  }
  return { filePath: data.filePath, thumbPath: data.thumbPath, url: data.url };
}

export async function deleteUpload(filePath: string, thumbPath: string): Promise<void> {
  const res = await fetch('/api/admin/upload', {
    method: 'DELETE',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ filePath, thumbPath }),
  });
  if (!res.ok) {
    const data: unknown = await res.json().catch(() => null);
    throw new Error(readErrorMessage(data, '删除上传文件失败'));
  }
}
