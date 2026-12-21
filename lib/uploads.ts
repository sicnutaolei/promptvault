import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import sharp from 'sharp';
import { ORIGINAL_DIR, THUMB_DIR } from './db';
import { mediaUrl } from './urls';
import { unlinkUpload } from './media';
import type { ImageRole } from './types';

/** 上传限制集中在这里：管理后台与 v1 上传接口共用，避免两套规则漂移。 */
export const DEFAULT_UPLOAD_MAX_MB = 10;
const ALLOWED_CLIENT_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp']);
const ALLOWED_REAL_FORMATS = new Set(['jpeg', 'png', 'webp']);
const MAX_PIXELS = 50_000_000;

export function uploadMaxMb(): number {
  const value = Number(process.env.UPLOAD_MAX_MB || DEFAULT_UPLOAD_MAX_MB);
  return Number.isFinite(value) && value > 0 ? value : DEFAULT_UPLOAD_MAX_MB;
}

export class UploadError extends Error {
  constructor(
    message: string,
    public readonly status = 400,
  ) {
    super(message);
    this.name = 'UploadError';
  }
}

export interface StoredUpload {
  role: ImageRole;
  filePath: string;
  thumbPath: string;
  url: string;
  thumbUrl: string;
}

/**
 * 校验并落盘一张图片：客户端声明的类型只做第一道拦截，最终以 sharp 识别出的真实格式为准。
 * 输出 original/<uuid>.webp（q90）与 thumb/<uuid>.webp（宽 400，q80）。
 * 任一步失败都会清掉本次写出的文件，成功后才返回相对路径。
 */
export async function storeUpload(file: File, role: ImageRole): Promise<StoredUpload> {
  const maxMb = uploadMaxMb();
  if (file.size <= 0) throw new UploadError('图片文件为空');
  if (file.size > maxMb * 1024 * 1024) throw new UploadError(`图片不能超过 ${maxMb} MB`, 413);
  if (file.type === 'image/svg+xml') throw new UploadError('不支持 SVG');
  if (!ALLOWED_CLIENT_TYPES.has((file.type || '').toLowerCase())) {
    throw new UploadError('仅支持 jpg / png / webp');
  }
  if ((file.name || '').toLowerCase().endsWith('.svg')) throw new UploadError('不支持 SVG');

  const buffer = Buffer.from(await file.arrayBuffer());
  const uuid = crypto.randomUUID();
  const filePath = `original/${uuid}.webp`;
  const thumbPath = `thumb/${uuid}.webp`;
  const originalAbs = path.join(ORIGINAL_DIR, `${uuid}.webp`);
  const thumbAbs = path.join(THUMB_DIR, `${uuid}.webp`);
  fs.mkdirSync(ORIGINAL_DIR, { recursive: true });
  fs.mkdirSync(THUMB_DIR, { recursive: true });

  try {
    const input = sharp(buffer, { failOn: 'error', limitInputPixels: MAX_PIXELS }).rotate();
    const meta = await input.metadata();
    if (!meta.width || !meta.height) throw new UploadError('无法解析的图片文件');
    if (!meta.format || !ALLOWED_REAL_FORMATS.has(meta.format)) {
      throw new UploadError('仅支持 jpg / png / webp 图片');
    }
    if (meta.width * meta.height > MAX_PIXELS) {
      throw new UploadError('图片尺寸过大（超过 5000 万像素）', 413);
    }
    await input.clone().webp({ quality: 90 }).toFile(originalAbs);
    await input.clone().resize({ width: 400, withoutEnlargement: true }).webp({ quality: 80 }).toFile(thumbAbs);
  } catch (error) {
    unlinkUpload(filePath);
    unlinkUpload(thumbPath);
    if (error instanceof UploadError) throw error;
    throw new UploadError('无法解析的图片文件');
  }

  return {
    role,
    filePath,
    thumbPath,
    url: mediaUrl(filePath) as string,
    thumbUrl: mediaUrl(thumbPath) as string,
  };
}
